#!/usr/bin/env bash
# VaniGuru: one command to build the app and put it on a phone. A thin wrapper: it checks what
# the machine needs, then calls Gradle and scripts/vaniguru.sh, which do the work. Guide: SETUP.md.
#
#   ./setup.sh         [device options]
#                      check JDK, Android SDK and adb, then:
#                      - one USB phone connected: build → install → push the Gemma model, the
#                        NCERT pack and the speech models → launch   (scripts/vaniguru.sh up)
#                      - no phone connected: build the debug APK and say where it is
#   ./setup.sh check   what is installed and which assets are already in ~/vaniguru-models
#   ./setup.sh build   debug APK + unit tests, no device
#   ./setup.sh device  [device options]      as the first form, but never build-only: with no phone
#                                            it starts the VaniGuru_4GB emulator (scripts/vaniguru.sh up)
#   ./setup.sh rag     [--refetch]           NCERT pack + retrieval eval          (scripts/vaniguru.sh rag)
#   ./setup.sh evals   [--serial S]          all evals → learning curve           (scripts/vaniguru.sh learn)
#   ./setup.sh verify  [--serial S]          unit tests + smoke test + eval gates (scripts/vaniguru.sh verify)
#   ./setup.sh dataset                       training-data export, no training    (scripts/vaniguru.sh dataset)
#   ./setup.sh all     [device options] [--skip-rag] [--skip-evals]
#                      check → NCERT pack (if you have none) → build, install, push → evals
#   ./setup.sh docker                        optional: docker compose up --build (APK + unit tests)
#
# Device options are passed straight to scripts/vaniguru.sh:
#   --serial <serial> | --serial auto   which device (auto = the one USB phone connected)
#   --fresh                             start at the language screen instead of the main screen
#   --backend cpu|gpu|auto              force the model backend
#   --airplane                          also switch Airplane Mode on (never done on a phone otherwise)
#
# Environment: ANDROID_HOME (Android SDK; default ~/Library/Android/sdk),
#              VANIGURU_MODELS (model, NCERT pack, speech models; default ~/vaniguru-models).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VG="$ROOT/scripts/vaniguru.sh"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
MODELS="${VANIGURU_MODELS:-$HOME/vaniguru-models}"

say()  { printf '\n\033[1m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$*"; }
note() { printf '  %s\n' "$*"; }

# Looks only at what is installed. It never starts adb or touches a device.
check() {
  local fail=0 adb aapt2 free_gb
  need() { if eval "$2" >/dev/null 2>&1; then ok "$1"; else bad "$1"; fail=1; fi; }

  say "Tools"
  need "JDK 17 or newer on PATH"                     'java -version 2>&1 | grep -Eq "version \"(1[7-9]|[2-9][0-9])"'
  need "Android SDK with platform 35 at $SDK (set ANDROID_HOME if it is elsewhere)" '[ -d "$SDK/platforms/android-35" ]'
  adb="$SDK/platform-tools/adb"; [ -x "$adb" ] || adb="$(command -v adb || true)"
  need "adb (SDK platform-tools)"                    '[ -n "$adb" ] && [ -x "$adb" ]'
  aapt2="$(ls "$SDK"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"
  need "aapt2 (SDK build-tools; the install script uses it to prove the APK has no network permission)" '[ -n "$aapt2" ]'
  need "python3, 3.10 or newer (NCERT pack, evals, dataset export)" 'python3 -c "import sys; sys.exit(sys.version_info < (3, 10))"'
  need "curl"                                        'command -v curl'
  need "shasum (verifies the Sherpa-ONNX AAR)"       'command -v shasum'
  need "Gradle wrapper"                              '[ -x "$ROOT/gradlew" ]'
  if command -v say >/dev/null 2>&1 && command -v afconvert >/dev/null 2>&1; then
    ok "macOS say + afconvert (the speech-recognition eval makes its test clips with them)"
  else
    note "No macOS say/afconvert: the speech-recognition eval (tools/eval/run_stt_eval.py) needs a Mac."
  fi

  say "Disk"
  free_gb="$(df -g "$HOME" 2>/dev/null | awk 'NR==2 {print $4}' || true)"
  [ -n "$free_gb" ] || free_gb="$(df -BG "$HOME" 2>/dev/null | awk 'NR==2 {gsub("G","",$4); print $4}' || true)"
  if [ -n "$free_gb" ] && [ "$free_gb" -lt 6 ]; then
    note "${free_gb} GB free in your home folder. The model alone is 2.6 GB; the emulator needs about 12 GB."
  else
    ok "${free_gb:-?} GB free in your home folder"
  fi

  say "Assets in $MODELS (fetched or built on first use; never part of the repository)"
  if ls "$MODELS"/*.litertlm >/dev/null 2>&1; then ok "Gemma model present"
  else note "No .litertlm yet: './setup.sh' downloads Gemma 4 E2B (2.6 GB) from Hugging Face."; fi
  if [ -f "$MODELS/ncert/ncert_pack.db" ]; then ok "NCERT pack present"
  else note "No NCERT pack yet: './setup.sh rag' downloads the textbooks from ncert.nic.in and builds it (about 2 hours)."; fi
  if [ -f "$MODELS/sherpa/vad/silero_vad.onnx" ]; then ok "Sherpa-ONNX speech models present"
  else note "No speech models in $MODELS/sherpa: see SETUP.md, 'Speech models'. The app falls back to Gemma audio / Android."; fi

  return "$fail"
}

# The USB phones adb can see right now (emulators are left out, as scripts/vaniguru.sh does).
usb_phones() {
  local adb="$SDK/platform-tools/adb"
  [ -x "$adb" ] || adb="$(command -v adb || true)"
  [ -n "$adb" ] || return 0
  "$adb" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}' | grep -v '^emulator-' || true
}

apk_path="$ROOT/app/build/outputs/apk/debug/app-debug.apk"

build_apk() {
  say "Sherpa-ONNX AAR (pinned by SHA-256)"
  "$ROOT/scripts/fetch_sherpa.sh"
  say "Build: ./gradlew $*"
  (cd "$ROOT" && ./gradlew "$@" --console=plain -q)
  [ -f "$apk_path" ] || { bad "No APK at $apk_path"; exit 1; }
  ok "APK: app/build/outputs/apk/debug/app-debug.apk ($(du -h "$apk_path" | cut -f1))"
}

# No command, or only options: the default one-command setup.
cmd="${1:-start}"
case "$cmd" in --*) cmd="start" ;; *) [ $# -gt 0 ] && shift ;; esac

case "$cmd" in
  help|-h|--help) sed -n '2,29p' "${BASH_SOURCE[0]}" ;;

  start)
    check || { bad "Fix the items marked FAIL first (SETUP.md, Prerequisites)."; exit 1; }
    has_serial=0
    for a in "$@"; do [ "$a" = "--serial" ] && has_serial=1; done
    if [ "$has_serial" = 1 ]; then
      "$VG" up "$@"
    else
      phones="$(usb_phones)"
      case "$(echo "$phones" | grep -c . || true)" in
        1) say "Phone connected: $phones"
           "$VG" up --serial "$phones" "$@" ;;
        0) say "No phone connected: building the APK only"
           build_apk assembleDebug
           note "Next: connect an Android 10+ phone with USB debugging on and run ./setup.sh again."
           note "It installs the app and pushes the model, the NCERT pack and the speech models."
           note "No phone? ./setup.sh device uses the VaniGuru_4GB emulator instead (SETUP.md)." ;;
        *) bad "Several phones connected. Pick one: ./setup.sh --serial <serial>"; echo "$phones"; exit 1 ;;
      esac
    fi ;;

  build) check || { bad "Fix the items marked FAIL first (SETUP.md, Prerequisites)."; exit 1; }
         build_apk assembleDebug testDebugUnitTest
         ok "Unit tests passed (reports: app/build/reports/tests/testDebugUnitTest/index.html)" ;;

  check) check ;;

  device)  check || { bad "Fix the items marked FAIL first (SETUP.md, Prerequisites)."; exit 1; }
           "$VG" up "$@" ;;
  rag)     "$VG" rag "$@" ;;
  evals)   "$VG" learn "$@" ;;
  verify)  "$VG" verify "$@" ;;
  dataset) "$VG" dataset "$@" ;;

  docker)
    command -v docker >/dev/null 2>&1 || { bad "docker not found. Install Docker Desktop or Docker Engine with the Compose plugin."; exit 1; }
    (cd "$ROOT" && docker compose up --build) ;;

  all)
    skip_rag=0 skip_evals=0 pass=()
    for a in "$@"; do
      case "$a" in
        --skip-rag) skip_rag=1 ;;
        --skip-evals) skip_evals=1 ;;
        *) pass+=("$a") ;;
      esac
    done
    check || { bad "Fix the items marked FAIL first (SETUP.md, Prerequisites)."; exit 1; }

    say "1/3 NCERT pack"
    if [ -f "$MODELS/ncert/ncert_pack.db" ]; then
      note "Already built: $MODELS/ncert/ncert_pack.db (rebuild with ./setup.sh rag)."
    elif [ "$skip_rag" = 1 ]; then
      note "Skipped (--skip-rag): answers will not cite NCERT until you run ./setup.sh rag and ./setup.sh device."
    else
      "$VG" rag
    fi

    say "2/3 Build, install, push the model, the pack and the speech models"
    "$VG" up ${pass[@]+"${pass[@]}"}

    say "3/3 Evals and learning curve"
    if [ "$skip_evals" = 1 ]; then
      note "Skipped (--skip-evals). Run them later with ./setup.sh evals."
    else
      "$VG" learn ${pass[@]+"${pass[@]}"}
    fi ;;

  *) echo "Unknown command: $cmd (run ./setup.sh help)" >&2; exit 2 ;;
esac
