#!/usr/bin/env bash
# One command, end to end: preflight → build → unit tests → emulator → flash → 7-point smoke test.
#   scripts/verify_all.sh            emulator window visible
#   HEADLESS=1 scripts/verify_all.sh no window
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

"$ROOT/scripts/avd_create.sh"
"$ROOT/scripts/doctor.sh"

say "Build + unit tests"
(cd "$ROOT" && ./gradlew assembleDebug testDebugUnitTest --console=plain -q)
total=0; failed=0
for f in "$ROOT"/app/build/test-results/testDebugUnitTest/*.xml; do
  [ -f "$f" ] || continue
  t="$(grep -Eo 'tests="[0-9]+"' "$f" | head -1 | grep -Eo '[0-9]+')"
  x="$(grep -Eo 'failures="[0-9]+"' "$f" | head -1 | grep -Eo '[0-9]+')"
  e="$(grep -Eo 'errors="[0-9]+"' "$f" | head -1 | grep -Eo '[0-9]+')"
  total=$((total + t)); failed=$((failed + x + e))
done
if [ "$failed" -eq 0 ] && [ "$total" -gt 0 ]; then ok "$total unit tests passed"; else bad "$failed of $total unit tests failed"; exit 1; fi

"$ROOT/scripts/avd_start.sh"
SKIP_BUILD=1 "$ROOT/scripts/flash_demo.sh"
"$ROOT/scripts/smoke_test.sh"
