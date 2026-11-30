#!/usr/bin/env bash
# VaniGuru container entry point. See Dockerfile, docker-compose.yml and SETUP.md.
#
#   build             (default) Sherpa AAR check → debug APK → no-network-permission check →
#                     APK copied to /out → unit tests → summary and next step
#   rag [--refetch]   NCERT class 6-12 pack: scripts/vaniguru.sh rag
#                     (catalogue → download from ncert.nic.in → text → pack → retrieval eval)
#   retrieval-eval    scripts/eval_retrieval.sh against /models/ncert/ncert_pack.db
#   dataset           scripts/vaniguru.sh dataset (training-data export; no model is trained)
#   tools-test        Python tests of tools/ncert and tools/viva
#   <anything else>   run as a command in the project folder, e.g. `bash`
#
# Nothing here talks to a phone. Installing the APK, pushing the model and the device evals are
# host steps (./setup.sh, scripts/vaniguru.sh).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${VANIGURU_OUT:-/out}"
MODELS="${VANIGURU_MODELS:-$HOME/vaniguru-models}"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
REPORT="$ROOT/app/build/reports/retrieval-eval.md"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
cd "$ROOT"

step() { printf '\n\033[1;36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$*"; }
note() { printf '  %s\n' "$*"; }

# Files written to a bind mount belong to root inside the container; hand them to the owner of
# the mounted folder so the host user can read and delete them.
give_back() {
  local owner
  owner="$(stat -c '%u:%g' "$1" 2>/dev/null || true)"
  [ -n "$owner" ] && chown -R "$owner" "$1" 2>/dev/null || true
}

# scripts/vaniguru.sh looks for a connected phone unless a serial is set. The commands used
# here (rag, dataset) never touch a device, so give it a placeholder and skip that lookup.
no_device() { export VANIGURU_SERIAL="${VANIGURU_SERIAL:-none}"; }

copy_retrieval_report() {
  if [ -f "$REPORT" ]; then
    mkdir -p "$OUT" && cp "$REPORT" "$OUT/retrieval-eval.md" && give_back "$OUT"
    note "Report copied to out/retrieval-eval.md"
  fi
}

unit_test_totals() {
  python3 -I - "$ROOT/app/build/test-results/testDebugUnitTest" <<'PY'
import glob, re, sys
tests = failed = skipped = suites = 0
for path in glob.glob(sys.argv[1] + "/*.xml"):
    with open(path, encoding="utf-8") as handle:
        head = re.search(r"<testsuite\b[^>]*>", handle.read(4000))
    if not head:
        continue
    def count(name):
        found = re.search(name + r'="(\d+)"', head.group(0))
        return int(found.group(1)) if found else 0
    suites += 1
    tests += count("tests")
    failed += count("failures") + count("errors")
    skipped += count("skipped")
print(f"{tests} {failed} {skipped} {suites}")
PY
}

build() {
  mkdir -p "$OUT"

  step "1/5 Sherpa-ONNX AAR (version and SHA-256 pinned in scripts/fetch_sherpa.sh)"
  scripts/fetch_sherpa.sh
  ok "app/libs/sherpa-onnx AAR present and verified"

  step "2/5 Debug APK (./gradlew assembleDebug; the first run downloads Gradle and the libraries)"
  ./gradlew --no-daemon --console=plain assembleDebug
  [ -f "$APK" ] || { bad "No APK at $APK"; exit 1; }
  ok "Built $(basename "$APK") ($(du -h "$APK" | cut -f1))"

  step "3/5 The APK cannot reach a network"
  local aapt2 perms
  aapt2="$(ls "$SDK"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"
  if [ -n "$aapt2" ]; then
    perms="$("$aapt2" dump permissions "$APK")"
    if echo "$perms" | grep -Eq "android.permission.(INTERNET|ACCESS_NETWORK_STATE)"; then
      bad "The APK declares a network permission"; echo "$perms"; exit 1
    fi
    ok "No INTERNET / ACCESS_NETWORK_STATE permission in the merged manifest"
  else
    note "aapt2 not found in $SDK/build-tools: check skipped (scripts/flash_demo.sh runs it before installing)."
  fi

  step "4/5 Copy the APK to ./out"
  cp "$APK" "$OUT/vaniguru-debug.apk"
  (cd "$OUT" && sha256sum vaniguru-debug.apk > vaniguru-debug.apk.sha256)
  give_back "$OUT"
  ok "out/vaniguru-debug.apk"

  step "5/5 Unit tests (./gradlew testDebugUnitTest)"
  local status=0 tests failed skipped suites
  ./gradlew --no-daemon --console=plain testDebugUnitTest || status=$?
  read -r tests failed skipped suites <<<"$(unit_test_totals)"
  {
    echo "VaniGuru unit tests (./gradlew testDebugUnitTest)"
    echo "tests=$tests failed=$failed skipped=$skipped suites=$suites gradle_exit=$status"
  } > "$OUT/unit-tests.txt"
  give_back "$OUT"
  if [ "$status" -eq 0 ] && [ "$failed" -eq 0 ] && [ "$tests" -gt 0 ]; then
    ok "$tests unit tests in $suites classes: 0 failed, $skipped skipped"
  else
    bad "$failed of $tests unit tests failed (Gradle exit code $status)"
    note "The APK was still copied to out/. Failing tests are listed in the Gradle output above."
  fi

  step "Next step: put it on a phone"
  cat <<'NEXT'
  The APK is in ./out on your computer. An Android app does not run in Docker: install it on an
  Android 10+ phone (arm64, USB debugging on) from the host.

    adb install -r -g out/vaniguru-debug.apk
        The app alone: it opens and runs, but without the Gemma model and the NCERT pack.

    ./setup.sh
        The full offline tutor: builds, installs, and pushes the Gemma 4 E2B model, the NCERT
        pack and the speech models from ~/vaniguru-models (downloads the model the first time).

  Details and troubleshooting: SETUP.md
NEXT
  [ "$status" -eq 0 ] && [ "$failed" -eq 0 ] && [ "$tests" -gt 0 ]
}

rag() {
  no_device
  mkdir -p "$MODELS"
  step "NCERT pack → $MODELS/ncert (the host's models folder, mounted at /models)"
  note "Without extracted text this downloads about 1,350 chapters from ncert.nic.in (about 2 hours)."
  note "The retrieval eval at the end runs Gradle quietly; its first run takes a few minutes."
  local status=0
  scripts/vaniguru.sh rag "$@" || status=$?
  give_back "$MODELS"
  copy_retrieval_report
  return "$status"
}

retrieval_eval() {
  step "Retrieval eval (the app's own retrieval code against the NCERT pack)"
  note "Gradle runs quietly here; the first run downloads it and takes a few minutes."
  local status=0
  scripts/eval_retrieval.sh "$@" || status=$?
  copy_retrieval_report
  return "$status"
}

dataset() {
  no_device
  mkdir -p "$MODELS"
  step "Training-data export → $MODELS/train (no model is trained)"
  note "Eval-verified answers come from artifacts/eval-*.json (written by the device eval on the host)."
  scripts/vaniguru.sh dataset "$@"
  give_back "$MODELS/train"
}

tools_test() {
  step "Python tests: tools/ncert"
  tools/.venv/bin/python -m unittest discover -s tools/ncert -p 'test_*.py'
  step "Python tests: tools/viva (pack-contract tests are skipped when no pack is mounted)"
  tools/.venv/bin/python -m unittest discover -s tools/viva -p 'test_*.py'
}

cmd="${1:-build}"
[ $# -gt 0 ] && shift
case "$cmd" in
  build)          build ;;
  rag)            rag "$@" ;;
  retrieval-eval) retrieval_eval "$@" ;;
  dataset)        dataset "$@" ;;
  tools-test)     tools_test ;;
  help|-h|--help) sed -n '2,14p' "${BASH_SOURCE[0]}" ;;
  *)              exec "$cmd" "$@" ;;
esac
