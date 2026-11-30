#!/usr/bin/env bash
# Shared settings. Sourced by every script in this directory; not meant to be run directly.
#
# Overrides (environment variables):
#   VANIGURU_AVD     emulator name            (default VaniGuru_4GB)
#   VANIGURU_PORT    emulator console port    (default 5580, must be even, 5554..5682)
#   VANIGURU_SERIAL  adb serial to target     (default emulator-$VANIGURU_PORT)
#   VANIGURU_MODELS  host folder with weights (default ~/vaniguru-models)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK/platform-tools/adb"
[ -x "$ADB" ] || ADB="$(command -v adb || true)"
# One adb for everything we start: two adb binaries of different versions (e.g. Homebrew's and
# the SDK's) restart each other's server and drop every connected device mid-run.
[ -x "$SDK/platform-tools/adb" ] && export PATH="$SDK/platform-tools:$PATH"
export VANIGURU_ADB="$ADB"
EMULATOR="$SDK/emulator/emulator"
AAPT2="$(ls "$SDK"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"

PKG="com.vaniguru.app"
ACTIVITY="$PKG/.MainActivity"
RECEIVER="$PKG/.debug.DebugCommandReceiver"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"

AVD_NAME="${VANIGURU_AVD:-VaniGuru_4GB}"
EMU_PORT="${VANIGURU_PORT:-5580}"
SERIAL="${VANIGURU_SERIAL:-emulator-$EMU_PORT}"
MODEL_DIR="${VANIGURU_MODELS:-$HOME/vaniguru-models}"
ARTIFACTS="$ROOT/artifacts"

# Always target our own device, so another running emulator is never touched.
adb_() { "$ADB" -s "$SERIAL" "$@"; }

say()  { printf '\033[1m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$*"; }
note() { printf '  %s\n' "$*"; }

device_online() { [ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)" = "device" ]; }

require_device() {
  if ! device_online; then
    echo "No device at $SERIAL. Start it with: scripts/avd_start.sh" >&2
    exit 1
  fi
}

# Send one command to the debug receiver (docs/KRD.md §8.5). Usage: dbg <cmd> [arg]
dbg() {
  local cmd="$1" arg="${2:-}" quoted
  quoted="$(printf '%q' "$arg")"
  adb_ shell "am broadcast -n $RECEIVER --es cmd $cmd --es arg $quoted" >/dev/null
}
