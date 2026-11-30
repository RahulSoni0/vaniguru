#!/usr/bin/env bash
# Build, install, flash the model and the NCERT pack if you have them, cut the network, cold-launch.
#   scripts/flash_demo.sh              full run
#   SKIP_BUILD=1 scripts/flash_demo.sh reuse the APK already built
#   KEEP_NETWORK=1 ...                 do not touch Airplane Mode (always on the owner's phone)
#   scripts/flash_demo.sh --fresh      demo the start flow: mic not granted, nothing sent, so the
#                                      app shows language, role and the mic step
# Without --fresh a guest session (Hinglish student) is started over the debug receiver and the
# app opens on Main (docs/REVAMP_SPEC.md §0.8.5). Nothing is seeded: no profiles exist any more.
# pm clear is never used: models and the pack live in filesDir.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"
require_device

FRESH=0
for a in "$@"; do
  case "$a" in
    --fresh) FRESH=1 ;;
    *) echo "unknown option: $a" >&2; exit 2 ;;
  esac
done

say "1. Build debug APK"
if [ "${SKIP_BUILD:-0}" = "1" ] && [ -f "$APK" ]; then
  note "Skipped (SKIP_BUILD=1)."
else
  (cd "$ROOT" && ./gradlew assembleDebug --console=plain -q)
fi
[ -f "$APK" ] || { echo "APK not found at $APK" >&2; exit 1; }

say "2. Prove the APK cannot reach a network"
perms="$("$AAPT2" dump permissions "$APK")"
if echo "$perms" | grep -Eq "android.permission.(INTERNET|ACCESS_NETWORK_STATE)"; then
  bad "APK declares a network permission"; echo "$perms"; exit 1
fi
ok "No INTERNET / ACCESS_NETWORK_STATE permission in the merged manifest"
# docs/REVAMP_SPEC.md §0.5: nothing about a learner is stored, and nothing may leave the phone.
manifest="$("$AAPT2" dump xmltree --file AndroidManifest.xml "$APK")"
if ! echo "$manifest" | grep -Eq 'android:allowBackup\([^)]*\)=false'; then
  bad "allowBackup is not false in the merged manifest"; exit 1
fi
if echo "$manifest" | grep -Eq 'FileProvider|android:grantUriPermissions'; then
  bad "the merged manifest has a file-sharing provider"; exit 1
fi
ok "allowBackup=false and no file-sharing provider"

if [ "$FRESH" = 1 ]; then
  say "3. Install (RECORD_AUDIO not granted: --fresh demos the mic step)"
  adb_ install -r "$APK" >/dev/null
  # An in-place update keeps an earlier grant, so take it back explicitly.
  adb_ shell pm revoke "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
  adb_ shell pm clear-permission-flags "$PKG" android.permission.RECORD_AUDIO user-set user-fixed >/dev/null 2>&1 || true
  ok "Installed $PKG (microphone not granted)"
else
  say "3. Install (RECORD_AUDIO granted)"
  adb_ install -r -g "$APK" >/dev/null
  ok "Installed $PKG"
fi

# Copy a host file into the app's private storage, skipping the copy when the size already
# matches and verifying it afterwards. Usage: push_into_sandbox <host file> <path under the app dir>
push_into_sandbox() {
  local src="$1" dst="$2" host_bytes dev_bytes tmp="/data/local/tmp/vaniguru_push.bin"
  host_bytes="$(stat -f %z "$src" 2>/dev/null || stat -c %s "$src")"
  dev_bytes="$(adb_ shell "run-as $PKG stat -c %s $dst 2>/dev/null" | tr -d '\r' || true)"
  if [ "$dev_bytes" = "$host_bytes" ]; then
    ok "$(basename "$src") already on device and size matches ($host_bytes bytes) — push skipped"
    return 0
  fi
  note "Pushing $(basename "$src") ($(du -h "$src" | cut -f1))..."
  adb_ push "$src" "$tmp" >/dev/null
  adb_ shell "run-as $PKG mkdir -p $(dirname "$dst")"
  # Pipe from the shell user into the sandbox. A plain `run-as cp` is blocked by SELinux on
  # some Android versions; `adb exec-in` straight from the host truncates large files.
  # The temporary copy means the device briefly holds the file twice (fits in 12 GB).
  adb_ shell "cat $tmp | run-as $PKG sh -c 'cat > $dst'"
  adb_ shell rm -f "$tmp"
  dev_bytes="$(adb_ shell "run-as $PKG stat -c %s $dst" | tr -d '\r')"
  if [ "$dev_bytes" = "$host_bytes" ]; then
    ok "$(basename "$src") flashed and verified ($dev_bytes bytes)"
  else
    bad "Size mismatch after push: device $dev_bytes, host $host_bytes"; exit 1
  fi
}

say "4. Offline model"
# VANIGURU_MODEL picks a specific file; otherwise the largest .litertlm in the models folder.
MODEL_SRC="${VANIGURU_MODEL:-}"
if [ -z "$MODEL_SRC" ]; then
  MODEL_SRC="$(ls -S "$MODEL_DIR"/*.litertlm 2>/dev/null | head -1 || true)"
fi
if [ -z "$MODEL_SRC" ]; then
  note "No .litertlm in $MODEL_DIR. Running without a model (pill reads RAG)."
else
  MODEL_NAME="$(basename "$MODEL_SRC")"
  # One model at a time: drop any other weights so the app cannot pick a stale file.
  adb_ shell "run-as $PKG sh -c 'for f in files/models/*.litertlm; do [ \"\$f\" = files/models/$MODEL_NAME ] || rm -f \"\$f\"; done'" >/dev/null 2>&1 || true
  push_into_sandbox "$MODEL_SRC" "files/models/$MODEL_NAME"
fi

say "5. NCERT content pack"
PACK_SRC="${VANIGURU_PACK:-$MODEL_DIR/ncert/ncert_pack.db}"
if [ -f "$PACK_SRC" ]; then
  push_into_sandbox "$PACK_SRC" "files/ncert/ncert_pack.db"
else
  note "No pack at $PACK_SRC. Build it with scripts/build_pack.sh; answers will not cite NCERT."
fi

say "5b. Offline speech models (Sherpa-ONNX)"
SHERPA_SRC="$MODEL_DIR/sherpa"
if [ -f "$SHERPA_SRC/vad/silero_vad.onnx" ]; then
  push_into_sandbox "$SHERPA_SRC/vad/silero_vad.onnx" "files/sherpa/vad/silero_vad.onnx"
  for dir in "$SHERPA_SRC"/asr/*/; do
    name="$(basename "$dir")"
    [ -f "$dir/model.int8.onnx" ] || continue
    push_into_sandbox "$dir/tokens.txt" "files/sherpa/asr/$name/tokens.txt"
    push_into_sandbox "$dir/model.int8.onnx" "files/sherpa/asr/$name/model.int8.onnx"
  done
else
  note "No Sherpa models in $SHERPA_SRC: speech uses the model's audio encoder or Android's recogniser."
fi

say "6. Cut the network"
if [ "${KEEP_NETWORK:-0}" = "1" ]; then
  note "Skipped (KEEP_NETWORK=1)."
else
  adb_ shell cmd connectivity airplane-mode enable >/dev/null
  adb_ shell svc wifi disable >/dev/null 2>&1 || true
  adb_ shell svc data disable >/dev/null 2>&1 || true
  if [ "$(adb_ shell settings get global airplane_mode_on | tr -d '\r')" = "1" ]; then
    ok "Airplane Mode is on"
  else
    bad "Airplane Mode did not turn on"; exit 1
  fi
fi

say "7. Cold launch"
adb_ logcat -c
adb_ shell am force-stop "$PKG"
adb_ shell am start -n "$ACTIVITY" >/dev/null
for _ in $(seq 1 60); do
  line="$(adb_ logcat -d -s VaniGuru:D 2>/dev/null | grep -m1 'SMOKE app.ready' || true)"
  [ -n "$line" ] && break
  sleep 1
done
if [ -n "${line:-}" ]; then
  ok "App ready — ${line##*SMOKE }"
else
  bad "App did not report ready within 60 s (adb -s $SERIAL logcat -s VaniGuru:D)"; exit 1
fi

# The route after a cold launch; waits up to $1 seconds for `SMOKE route name=<x>` from the app.
wait_route() {
  local want="$1" timeout="${2:-20}" line=""
  for _ in $(seq 1 "$timeout"); do
    line="$(adb_ logcat -d -s VaniGuru:D 2>/dev/null | grep -E "SMOKE route name=" | tail -1 || true)"
    case "$line" in *"route name=$want"*) return 0 ;; esac
    sleep 1
  done
  return 1
}

dbg_wait() {
  # dbg_wait <cmd> <arg> <marker regex> [timeout]: send a debug command and wait for its marker.
  local cmd="$1" arg="$2" re="$3" timeout="${4:-20}"
  dbg "$cmd" "$arg"
  for _ in $(seq 1 "$timeout"); do
    adb_ logcat -d -s VaniGuru:D 2>/dev/null | grep -Eq -- "$re" && return 0
    sleep 1
  done
  return 1
}

if [ "$FRESH" = 1 ]; then
  say "8. Start-flow demo (--fresh)"
  if wait_route Onboarding 20; then ok "Opens on the start flow (language first)"; else bad "Did not open on the start flow"; exit 1; fi
else
  say "8. Guest session (Hinglish student) and open on Main"
  # Every launch starts on the start flow; the debug command completes it in RAM (§0.8.5).
  wait_route Onboarding 20 || { bad "Did not start on the start flow"; exit 1; }
  dbg_wait session "lang=HINGLISH role=STUDENT" 'SMOKE session\.start lang=HINGLISH role=STUDENT .*source=debug' \
    || { bad "Session not confirmed (no 'SMOKE session.start … source=debug')"; exit 1; }
  ok "Guest session started (nothing written)"
  if wait_route Main 20; then ok "On Main"; else bad "Did not reach Main"; exit 1; fi
fi
