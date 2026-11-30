#!/usr/bin/env bash
# Make an exact copy of a working VaniGuru device on another adb device.
#
#   scripts/clone_device.sh --from emulator-5580 --to <serial> [--with-voices] [--keep-network]
#
# What is copied, and how it is checked:
#   1. The installed APK itself (pulled from the source, so the build is byte-identical).
#   2. RECORD_AUDIO grant state.
#   3. All app data: files/ (Gemma model, NCERT pack, Sherpa models, debug clips), databases/
#      (the curriculum; no learner data since docs/REVAMP_SPEC.md §0.5, and the app deletes any
#      copied learner.db on its next cold start) and shared_prefs/ (only mic_asked). Large files
#      are skipped when the target already has an identical copy (md5). Files the source does
#      not have are removed from the target, so the copy is exact.
#   4. Airplane Mode and media volume.
#   5. TTS voices: Google TTS keeps voice data in its own private storage, which adb cannot
#      copy without root, so the script reports which languages the target can speak and,
#      with --with-voices, installs the missing voice packs through the TTS settings UI
#      (the target needs internet for that minute; Airplane Mode is restored after).
# Every copied file is verified by md5 on the target. Requires a debug build (run-as).
#
# Never point --to at the owner's phone (<device-serial>): this script copies Airplane Mode and
# media volume, which must not be changed there. Use flash_demo.sh with KEEP_NETWORK=1 instead.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

FROM="" TO="" WITH_VOICES=0 KEEP_NETWORK=0
while [ $# -gt 0 ]; do
  case "$1" in
    --from) FROM="$2"; shift 2 ;;
    --to) TO="$2"; shift 2 ;;
    --with-voices) WITH_VOICES=1; shift ;;
    --keep-network) KEEP_NETWORK=1; shift ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -n "$FROM" ] && [ -n "$TO" ] || { echo "Usage: $0 --from <serial> --to <serial> [--with-voices]" >&2; exit 2; }
[ "$FROM" != "$TO" ] || { echo "--from and --to are the same device" >&2; exit 2; }

src() { "$ADB" -s "$FROM" "$@"; }
dst() { "$ADB" -s "$TO" "$@"; }
TMP_HOST="$(mktemp -d)"; trap 'rm -rf "$TMP_HOST"' EXIT
TMP_DEV="/data/local/tmp/vaniguru_clone"
LARGE_DIRS="files/models files/ncert files/sherpa"

say "0. Preflight"
for s in "$FROM" "$TO"; do
  [ "$("$ADB" -s "$s" get-state 2>/dev/null || true)" = "device" ] || { bad "$s is not online"; exit 1; }
done
src shell pm path "$PKG" >/dev/null 2>&1 || { bad "$PKG is not installed on $FROM"; exit 1; }
abi="$(dst shell getprop ro.product.cpu.abi | tr -d '\r')"
api="$(dst shell getprop ro.build.version.sdk | tr -d '\r')"
case "$abi" in arm64-v8a|x86_64) ok "target ABI $abi, API $api" ;; *) bad "target ABI $abi is not supported (LiteRT-LM ships arm64-v8a and x86_64)"; exit 1 ;; esac
[ "$api" -ge 29 ] || { bad "target is API $api; VaniGuru needs Android 10 (API 29) or newer"; exit 1; }
need_kb="$(src shell "run-as $PKG du -sk files databases shared_prefs" | awk '{s+=$1} END {print s}')"
free_kb="$(dst shell df -k /data | awk 'NR==2 {print $4}')"
# The largest file passes through /data/local/tmp once, so allow for it twice.
if [ "$free_kb" -lt $(( need_kb + 2700000 )) ]; then
  bad "target has $((free_kb / 1024)) MB free on /data; needs about $(( (need_kb + 2700000) / 1024 )) MB"; exit 1
fi
ok "space: copying $((need_kb / 1024)) MB, target has $((free_kb / 1024)) MB free"

say "1. Same APK"
src shell am force-stop "$PKG"
apk_path="$(src shell pm path "$PKG" | head -1 | sed 's/^package://' | tr -d '\r')"
src pull "$apk_path" "$TMP_HOST/base.apk" >/dev/null
dst shell am force-stop "$PKG" >/dev/null 2>&1 || true
dst install -r -d "$TMP_HOST/base.apk" >/dev/null
src_ver="$(src shell dumpsys package "$PKG" | grep -m1 versionName | tr -d '\r ')"
ok "installed the source's APK ($(du -h "$TMP_HOST/base.apk" | cut -f1), $src_ver)"
if src shell dumpsys package "$PKG" | grep -q "android.permission.RECORD_AUDIO: granted=true"; then
  dst shell pm grant "$PKG" android.permission.RECORD_AUDIO && ok "RECORD_AUDIO granted (as on source)"
else
  dst shell pm revoke "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true; ok "RECORD_AUDIO not granted (as on source)"
fi

manifest() { # <adb fn> -> "md5  size  path" per file, sorted
  "$1" shell "run-as $PKG sh -c 'for f in \$(find files databases shared_prefs -type f 2>/dev/null); do echo \"\$(md5sum \"\$f\" | cut -d\" \" -f1) \$(stat -c %s \"\$f\") \$f\"; done'" | tr -d '\r' | sort -k3
}

say "2. App data"
note "Fingerprinting every file on $FROM (md5 of ~3 GB takes a minute)..."
manifest src > "$TMP_HOST/src.manifest"
manifest dst > "$TMP_HOST/dst.manifest" || true
note "$(wc -l < "$TMP_HOST/src.manifest" | tr -d ' ') files on source"
dst shell "rm -rf $TMP_DEV && mkdir -p $TMP_DEV && chmod 777 $TMP_DEV"

is_large() { local p="$1" d; for d in $LARGE_DIRS; do case "$p" in "$d"/*) return 0 ;; esac; done; return 1; }

# Large assets one by one, skipped when identical on the target.
copied=0 skipped=0
# The list is read on fd 3: adb reads stdin and would otherwise swallow the rest of the list.
while read -r md5 size path <&3; do
  is_large "$path" || continue
  if grep -q "^$md5 $size $path\$" "$TMP_HOST/dst.manifest"; then skipped=$((skipped + 1)); continue; fi
  note "copying $path ($(( size / 1048576 )) MB)"
  src exec-out "run-as $PKG cat $path" > "$TMP_HOST/blob"
  [ "$(md5 -q "$TMP_HOST/blob")" = "$md5" ] || { bad "checksum changed while reading $path from $FROM"; exit 1; }
  dst push "$TMP_HOST/blob" "$TMP_DEV/blob" >/dev/null
  dst shell "run-as $PKG mkdir -p $(dirname "$path") && cat $TMP_DEV/blob | run-as $PKG sh -c 'cat > $path' && rm -f $TMP_DEV/blob"
  rm -f "$TMP_HOST/blob"
  copied=$((copied + 1))
done 3< "$TMP_HOST/src.manifest"
ok "large assets: $copied copied, $skipped already identical"

# Everything else (databases, preferences, small files) as one tar.
small_paths="$(awk '{print $3}' "$TMP_HOST/src.manifest" | while read -r p; do is_large "$p" || echo "$p"; done | tr '\n' ' ')"
if [ -n "$small_paths" ]; then
  src exec-out "run-as $PKG tar -cf - $small_paths" > "$TMP_HOST/small.tar"
  dst push "$TMP_HOST/small.tar" "$TMP_DEV/small.tar" >/dev/null
  dst shell "run-as $PKG rm -rf databases shared_prefs; cat $TMP_DEV/small.tar | run-as $PKG sh -c 'tar -xf -' && rm -f $TMP_DEV/small.tar"
  ok "databases, preferences and small files copied ($(du -h "$TMP_HOST/small.tar" | cut -f1))"
fi

# Remove what the source does not have, so the copy is exact.
manifest dst > "$TMP_HOST/dst.manifest"
extra="$(awk '{print $3}' "$TMP_HOST/dst.manifest" | grep -vxF -f <(awk '{print $3}' "$TMP_HOST/src.manifest") || true)"
if [ -n "$extra" ]; then
  for p in $extra; do dst shell "run-as $PKG rm -f $p" < /dev/null; done
  ok "removed $(echo "$extra" | wc -l | tr -d ' ') file(s) the source does not have"
  manifest dst > "$TMP_HOST/dst.manifest"
fi
dst shell "rm -rf $TMP_DEV"

say "3. Verify"
if diff -q "$TMP_HOST/src.manifest" "$TMP_HOST/dst.manifest" >/dev/null; then
  ok "all $(wc -l < "$TMP_HOST/src.manifest" | tr -d ' ') files identical (md5 + size)"
else
  bad "target differs from source:"; diff "$TMP_HOST/src.manifest" "$TMP_HOST/dst.manifest" | head -20; exit 1
fi

say "4. Device settings"
vol="$(src shell cmd media_session volume --stream 3 --get 2>/dev/null | grep -Eo 'volume is [0-9]+' | grep -Eo '[0-9]+' || echo "")"
[ -n "$vol" ] && dst shell cmd media_session volume --stream 3 --set "$vol" >/dev/null 2>&1 && ok "media volume $vol (as on source)"

voices_of() { # <adb fn> -> lines "LANG locale" from the app's own TTS log
  "$1" shell am force-stop "$PKG"; "$1" logcat -c
  "$1" shell am start -n "$ACTIVITY" >/dev/null
  for _ in $(seq 1 40); do "$1" logcat -d -s AndroidTtsEngine:D | grep -q "tts.ready" && break; sleep 1; done
  for l in HINGLISH HINDI TAMIL ENGLISH; do
    "$1" shell "am broadcast -n $RECEIVER --es cmd lang --es arg $l" >/dev/null; sleep 1.5
    echo "$l $("$1" logcat -d -s AndroidTtsEngine:D | grep -Eo 'tts.language locale=[A-Za-z-]+' | tail -1 | cut -d= -f2)"
  done
  "$1" shell "am broadcast -n $RECEIVER --es cmd lang --es arg HINGLISH" >/dev/null
}
voices_of src > "$TMP_HOST/src.voices"; voices_of dst > "$TMP_HOST/dst.voices"
missing_voice=0
while read -r lang loc <&3; do
  got="$(awk -v l="$lang" '$1==l {print $2}' "$TMP_HOST/dst.voices")"
  if [ "$got" = "$loc" ]; then ok "voice $lang: $got"; else bad "voice $lang: source $loc, target ${got:-none}"; missing_voice=1; fi
done 3< "$TMP_HOST/src.voices"

if [ "$missing_voice" = 1 ] && [ "$WITH_VOICES" = 1 ]; then
  note "Installing missing voice packs on $TO (needs internet for a few minutes)..."
  # Airplane Mode off is not enough: an earlier run (or this script) may have disabled data and Wi-Fi.
  dst shell cmd connectivity airplane-mode disable
  dst shell svc wifi enable >/dev/null 2>&1 || true
  dst shell svc data enable >/dev/null 2>&1 || true
  online=0
  for _ in $(seq 1 30); do dst shell ping -c1 -W2 dl.google.com >/dev/null 2>&1 && { online=1; break; }; sleep 1; done
  if [ "$online" = 0 ]; then
    bad "$TO cannot resolve dl.google.com. On an emulator restart it with VANIGURU_DNS=192.168.0.1,8.8.8.8 (scripts/avd_start.sh); on a phone connect it to Wi-Fi."
  else
    ui() { VANIGURU_SERIAL="$TO" python3 -I "$ROOT/tools/device/ui.py" "$@"; }
    for name in "Hindi (India)" "Tamil (India)" "English (India)"; do
      # (no `case` inside $(...): macOS bash 3.2 cannot parse it)
      if [[ "$name" == Hindi* ]]; then lang_of_name=HINDI; elif [[ "$name" == Tamil* ]]; then lang_of_name=TAMIL; else lang_of_name=ENGLISH; fi
      want="$(awk -v l="$lang_of_name" '$1==l {print $2}' "$TMP_HOST/src.voices")"
      have="$(awk -v l="$lang_of_name" '$1==l {print $2}' "$TMP_HOST/dst.voices")"
      [ "$want" = "$have" ] && continue
      dst shell am force-stop com.google.android.tts
      dst shell am start -a android.speech.tts.engine.INSTALL_TTS_DATA -p com.google.android.tts >/dev/null; sleep 4
      for _ in 1 2 3 4; do dst shell input swipe 360 400 360 1200 150; done   # back to the top of the list
      found=0
      for _ in $(seq 1 30); do ui tap "$name" >/dev/null && { found=1; break; }; dst shell input swipe 360 1000 360 600 400; sleep 0.8; done
      if [ "$found" = 0 ]; then note "$name is not offered on this device"; continue; fi
      sleep 3
      ui tap "Download voice pack" >/dev/null && note "$name: download started" || note "$name: already downloading or installed"
    done
    dst shell input keyevent KEYCODE_HOME
    # Installed means the app can actually select the voice; the download runs in the background.
    for _ in $(seq 1 18); do
      sleep 20; dst shell am force-stop com.google.android.tts
      voices_of dst > "$TMP_HOST/dst.voices"
      diff -q <(sort "$TMP_HOST/src.voices") <(sort "$TMP_HOST/dst.voices") >/dev/null && break
    done
    while read -r lang loc <&3; do
      got="$(awk -v l="$lang" '$1==l {print $2}' "$TMP_HOST/dst.voices")"
      if [ "$got" = "$loc" ]; then ok "voice $lang: $got"; else bad "voice $lang still ${got:-none} (source $loc); install it in Settings → Text-to-speech"; fi
    done 3< "$TMP_HOST/src.voices"
  fi
elif [ "$missing_voice" = 1 ]; then
  note "Re-run with --with-voices (target needs internet for a minute), or install the voices in Settings → Text-to-speech."
fi

if [ "$KEEP_NETWORK" = 1 ]; then
  note "Network left as is (--keep-network)."
elif [ "$(src shell settings get global airplane_mode_on | tr -d '\r')" = "1" ]; then
  dst shell cmd connectivity airplane-mode enable; dst shell svc wifi disable >/dev/null 2>&1 || true; dst shell svc data disable >/dev/null 2>&1 || true
  ok "Airplane Mode on (as on source)"
fi

say "5. Launch on $TO"
dst logcat -c; dst shell am force-stop "$PKG"; dst shell am start -n "$ACTIVITY" >/dev/null
ready=""
for _ in $(seq 1 90); do ready="$(dst logcat -d -s VaniGuru:D | grep -m1 'SMOKE app.ready' || true)"; [ -n "$ready" ] && break; sleep 1; done
if [ -n "$ready" ]; then ok "${ready##*SMOKE }"; else bad "app did not report ready on $TO"; exit 1; fi
dst logcat -d -s VaniGuru:D | grep -Eo 'SMOKE (knowledge\.ready chunks=[0-9]+|route name=[A-Za-z]+)' | sort -u | sed 's/^/  /'
mkdir -p "$ARTIFACTS"; dst exec-out screencap -p > "$ARTIFACTS/clone-$TO.png"
say "Clone of $FROM on $TO is complete. Screenshot: ${ARTIFACTS#$ROOT/}/clone-$TO.png"
