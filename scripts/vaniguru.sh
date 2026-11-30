#!/usr/bin/env bash
# VaniGuru — one script for the whole setup. Run with no arguments for help.
#
#   scripts/vaniguru.sh up      [--serial S] [--fresh] [--backend cpu|gpu|auto]   build → assets → install → launch
#   scripts/vaniguru.sh setup   [--serial S] [--fresh]        everything from zero on a device, then verify and launch
#   scripts/vaniguru.sh clone   --from A --to B [--with-voices]   exact copy of a working device (APK + all app data)
#   scripts/vaniguru.sh rag     [--refetch]                   NCERT 6–12: catalogue → download → text → pack → retrieval eval
#   scripts/vaniguru.sh learn   [--serial S]                  all evals → history → learning curve → next work list
#   scripts/vaniguru.sh dataset                               training dataset export (JSONL) for a future fine-tune
#   scripts/vaniguru.sh verify  [--serial S]                  unit tests + smoke test + all eval gates
#   scripts/vaniguru.sh doctor | devices | emulator [start|stop]
#
# Device: --serial <serial> | --serial auto (the one connected USB phone). With neither: the USB
# phone if exactly one is connected, otherwise the VaniGuru_4GB emulator (emulator-5580, started if
# needed). Other emulators are never picked automatically.
# Works the same on a real phone (arm64, Android 10+, USB debugging on). On a real phone your
# Airplane Mode and volume are left alone unless you pass --airplane; the app has no internet
# permission either way.
# Off-device assets live in ~/vaniguru-models (VANIGURU_MODELS): Gemma .litertlm, ncert/ncert_pack.db, sherpa/.
# Everything is offline once those assets exist; only `rag --refetch`, the first model/Sherpa download
# and installing TTS voices on a new device need internet.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"

cmd="${1:-help}"; shift || true
SERIAL_ARG="" FRESH="" AIRPLANE=0 BACKEND="" REST=()
while [ $# -gt 0 ]; do
  case "$1" in
    --serial) SERIAL_ARG="$2"; shift 2 ;;
    --fresh) FRESH="--fresh"; shift ;;
    --airplane) AIRPLANE=1; shift ;;
    --backend) BACKEND="$2"; shift 2 ;;
    *) REST+=("$1"); shift ;;
  esac
done
ADB_BIN="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"; [ -x "$ADB_BIN" ] || ADB_BIN="$(command -v adb || true)"
connected() { "$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1}'; }
if [ "$SERIAL_ARG" = "auto" ]; then
  phones="$(connected | grep -v '^emulator-' || true)"
  case "$(echo "$phones" | grep -c . )" in
    1) SERIAL_ARG="$phones" ;;
    0) echo "No USB phone connected (enable USB debugging and accept the prompt on the phone)." >&2; exit 1 ;;
    *) echo "Several phones connected; pick one with --serial:" >&2; echo "$phones" >&2; exit 1 ;;
  esac
elif [ -z "$SERIAL_ARG" ] && [ -z "${VANIGURU_SERIAL:-}" ]; then
  # Default: exactly one USB phone → that phone. Never an arbitrary emulator (it may be someone
  # else's); otherwise the VaniGuru_4GB emulator from _env.sh.
  phones="$(connected | grep -v '^emulator-' || true)"
  [ "$(echo "$phones" | grep -c .)" = 1 ] && SERIAL_ARG="$phones"
fi
[ -n "$SERIAL_ARG" ] && export VANIGURU_SERIAL="$SERIAL_ARG"
source "$HERE/_env.sh"
IS_EMULATOR=0; [[ "$SERIAL" == emulator-* ]] && IS_EMULATOR=1
# Real phone: never switch the owner's network off or mute it unless asked.
if [ "$IS_EMULATOR" = 0 ] && [ "$AIRPLANE" = 0 ]; then export KEEP_NETWORK=1; fi

step() { printf '\n\033[1;36m== %s ==\033[0m\n' "$*"; }

ensure_assets() {
  step "Assets in $MODEL_DIR"
  mkdir -p "$MODEL_DIR"
  if ! ls "$MODEL_DIR"/*.litertlm >/dev/null 2>&1; then
    note "Downloading Gemma 4 E2B (2.6 GB, Apache-2.0, ungated)..."
    curl -L --fail --retry 5 -C - -o "$MODEL_DIR/gemma-4-E2B-it.litertlm" \
      https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm
  fi
  ok "model: $(basename "$(ls -S "$MODEL_DIR"/*.litertlm | head -1)")"
  "$HERE/fetch_sherpa.sh" >/dev/null && ok "Sherpa-ONNX AAR pinned and verified"
  if [ -f "$MODEL_DIR/sherpa/vad/silero_vad.onnx" ]; then ok "Sherpa speech models present"
  else note "No Sherpa models in $MODEL_DIR/sherpa (see docs/SHERPA_NOTES.md); speech falls back to Gemma audio / Android."; fi
  if [ -f "$MODEL_DIR/ncert/ncert_pack.db" ]; then ok "NCERT pack present"
  elif find "$MODEL_DIR/ncert/text" -name '*.json' -print -quit 2>/dev/null | grep -q .; then
    note "Building the NCERT pack from the extracted text..."; SKIP_INGEST=1 "$HERE/build_pack.sh"
  else
    note "No NCERT text yet: run 'scripts/vaniguru.sh rag' (downloads ~1,350 chapters, about 2 hours)."
  fi
}

ensure_device() {
  if device_online; then check_device; return 0; fi
  if [ "$SERIAL" = "emulator-$EMU_PORT" ]; then
    step "Starting the $AVD_NAME emulator"
    "$HERE/avd_start.sh"
  else
    bad "No device at $SERIAL. Connect it with USB debugging, or run: scripts/vaniguru.sh devices"; exit 1
  fi
}

check_device() {
  local abi api free_mb name
  abi="$(adb_ shell getprop ro.product.cpu.abi | tr -d '\r')"
  api="$(adb_ shell getprop ro.build.version.sdk | tr -d '\r')"
  name="$(adb_ shell getprop ro.product.model | tr -d '\r')"
  free_mb="$(adb_ shell df -k /data | awk 'NR==2 {print int($4/1024)}')"
  step "Device $SERIAL ($name, Android API $api, $abi, $free_mb MB free)"
  case "$abi" in arm64-v8a|x86_64) ;; *) bad "CPU $abi is not supported: the on-device model needs arm64-v8a (all recent phones) or x86_64"; exit 1 ;; esac
  [ "$api" -ge 29 ] || { bad "Android API $api is too old; VaniGuru needs Android 10 (API 29) or newer"; exit 1; }
  [ "$free_mb" -ge 3500 ] || bad "Only $free_mb MB free: the model, NCERT pack and speech models need about 3 GB, plus 2.6 GB briefly while copying"
  if [ "$IS_EMULATOR" = 0 ]; then
    note "Real phone: Airplane Mode and volume stay as they are$( [ "$AIRPLANE" = 1 ] && echo ' (except: --airplane turns Airplane Mode on)')."
    note "Speech output uses the phone's own TTS voices. For Hindi/Tamil, install them in Settings → Text-to-speech → Google → Install voice data."
  fi
}

apply_backend() {
  # --backend cpu|gpu|auto: per-device model backend (files/models/backend). auto = GPU on phones,
  # CPU on emulators. Measured on a Galaxy S9+: GPU first word 8.5-15 s, CPU 55 s.
  case "$BACKEND" in
    cpu|gpu) adb_ shell "run-as $PKG sh -c 'echo $BACKEND > files/models/backend'"; adb_ shell am force-stop "$PKG"; ok "model backend forced to $BACKEND" ;;
    auto) adb_ shell "run-as $PKG rm -f files/models/backend"; adb_ shell am force-stop "$PKG"; ok "model backend: automatic" ;;
    "") ;;
    *) bad "--backend must be cpu, gpu or auto" ;;
  esac
}

launch_ready() {
  step "Launch"
  adb_ shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  adb_ shell wm dismiss-keyguard >/dev/null 2>&1 || true
  adb_ shell am start -n "$ACTIVITY" >/dev/null
  say "VaniGuru is running on $SERIAL — fully offline. Tap the mic (or a starter) and ask a question."
}

case "$cmd" in
  help|-h|--help) sed -n '2,18p' "$0" ;;

  devices)
    "$ADB" devices -l | tail -n +2 | while read -r s state rest; do
      [ -n "$s" ] || continue
      echo "$s  $state  $(echo "$rest" | grep -Eo 'model:[^ ]+')  abi=$("$ADB" -s "$s" shell getprop ro.product.cpu.abi 2>/dev/null | tr -d '\r')  api=$("$ADB" -s "$s" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')"
    done ;;

  doctor) "$HERE/doctor.sh" ;;

  emulator)
    case "${REST[0]:-start}" in
      start) "$HERE/avd_create.sh"; "$HERE/avd_start.sh" ;;
      stop) "$HERE/avd_stop.sh" ;;
    esac ;;

  rag)
    step "RAG: NCERT class 6–12 content pack"
    if [[ " ${REST[*]:-} " == *" --refetch "* ]]; then "$HERE/build_pack.sh"; else SKIP_INGEST="${SKIP_INGEST:-$( find "$MODEL_DIR/ncert/text" -name '*.json' -print -quit 2>/dev/null | grep -q . && echo 1 || echo 0)}" "$HERE/build_pack.sh"; fi
    step "Retrieval eval on the new pack"
    "$HERE/eval_retrieval.sh" ;;

  up)
    ensure_assets
    ensure_device
    step "Build, install, push assets"
    "$HERE/flash_demo.sh" $FRESH
    apply_backend
    launch_ready ;;

  setup)
    "$HERE/doctor.sh" || true
    ensure_assets
    ensure_device
    step "Build + unit tests"
    (cd "$ROOT" && ./gradlew assembleDebug testDebugUnitTest --console=plain -q)
    step "Install and push assets"
    SKIP_BUILD=1 "$HERE/flash_demo.sh"
    step "Smoke test"
    "$HERE/smoke_test.sh"
    step "Reliability gates"
    "$HERE/eval_all.sh"
    python3 -I "$ROOT/tools/eval/learning_curve.py" --quiet || true
    if [ -n "$FRESH" ]; then SKIP_BUILD=1 "$HERE/flash_demo.sh" --fresh; else SKIP_BUILD=1 "$HERE/flash_demo.sh"; fi
    launch_ready ;;

  clone) "$HERE/clone_device.sh" ${REST[@]+"${REST[@]}"} ;;

  learn)
    ensure_device
    "$HERE/eval_all.sh" || true
    python3 -I "$ROOT/tools/eval/learning_curve.py" ;;

  dataset) python3 -I "$ROOT/tools/train/export_dataset.py" ${REST[@]+"${REST[@]}"} ;;

  verify)
    ensure_device
    (cd "$ROOT" && ./gradlew assembleDebug testDebugUnitTest --console=plain -q)
    SKIP_BUILD=1 "$HERE/flash_demo.sh"
    "$HERE/smoke_test.sh"
    "$HERE/eval_all.sh" ;;

  *) echo "Unknown command: $cmd (run scripts/vaniguru.sh help)" >&2; exit 2 ;;
esac
