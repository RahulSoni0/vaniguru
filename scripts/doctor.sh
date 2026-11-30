#!/usr/bin/env bash
# Preflight: is this machine ready to build, flash and demo VaniGuru?
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

fail=0
check() { if eval "$2" >/dev/null 2>&1; then ok "$1"; else bad "$1"; fail=1; fi; }

say "Toolchain"
check "JDK 17+ on PATH"                 'java -version 2>&1 | grep -Eq "version \"(1[7-9]|2[0-9])"'
check "Android SDK at $SDK"             '[ -d "$SDK/platforms/android-35" ]'
check "adb"                             '[ -x "$ADB" ]'
check "emulator binary"                 '[ -x "$EMULATOR" ]'
check "aapt2"                           '[ -x "$AAPT2" ]'
check "Gradle wrapper"                  '[ -x "$ROOT/gradlew" ]'

say "Emulator"
check "AVD $AVD_NAME exists (scripts/avd_create.sh)" '"$EMULATOR" -list-avds 2>/dev/null | grep -qx "$AVD_NAME"'
if device_online; then ok "$SERIAL is online"; else note "$SERIAL is not running yet (scripts/avd_start.sh)"; fi

say "Disk"
free_gb="$(df -g "$HOME" | awk 'NR==2 {print $4}')"
# A fresh setup needs room for the emulator image, the model and its copy on the device.
# Once the emulator exists most of that is already allocated, so only a small margin is needed.
need_gb=12
[ -d "${ANDROID_AVD_HOME:-$HOME/.android/avd}/$AVD_NAME.avd" ] && need_gb=4
if [ "$free_gb" -ge "$need_gb" ]; then ok "${free_gb} GB free (need $need_gb)"; else bad "${free_gb} GB free — need about $need_gb GB"; fail=1; fi

say "On-device model (optional)"
model="$(ls -S "$MODEL_DIR"/*.litertlm 2>/dev/null | head -1 || true)"
if [ -n "$model" ]; then
  ok "$(basename "$model") ($(du -h "$model" | cut -f1)) — flash_demo.sh pushes it and the pill reads LiteRT-LM"
else
  note "No .litertlm in $MODEL_DIR — the app runs without a model and the pill reads RAG."
  note "See docs/DEMO_RUNBOOK.md, Phase 1, to download one."
fi

say "NCERT content pack (optional)"
pack="$MODEL_DIR/ncert/ncert_pack.db"
if [ -f "$pack" ]; then
  ok "ncert_pack.db ($(du -h "$pack" | cut -f1)) — flash_demo.sh pushes it; answers cite NCERT class 6-12"
else
  chapters="$(find "$MODEL_DIR/ncert/text" -name '*.json' 2>/dev/null | wc -l | tr -d ' ')"
  note "No pack at $pack ($chapters chapters of extracted text on disk)."
  note "Build it with scripts/build_pack.sh (SKIP_INGEST=1 to reuse the text already extracted)."
fi

exit $fail
