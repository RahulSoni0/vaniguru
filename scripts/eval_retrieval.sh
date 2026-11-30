#!/usr/bin/env bash
# Host-side retrieval eval: the app's real retrieval code against the real NCERT pack, in seconds.
# Gates and report: docs/KRD.md §11. Usage: scripts/eval_retrieval.sh [pack.db]
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"
PACK="${1:-$MODEL_DIR/ncert/ncert_pack.db}"
[ -f "$PACK" ] || { echo "No pack at $PACK (scripts/build_pack.sh)" >&2; exit 1; }
cd "$ROOT"
set +e
./gradlew :app:testDebugUnitTest --tests '*RetrievalEvalTest*' "-Pvaniguru.retrievalEval=$PACK" --console=plain -q >/dev/null 2>&1
status=$?
xml="$(ls app/build/test-results/testDebugUnitTest/*RetrievalEvalTest*.xml 2>/dev/null | head -1)"
if [ -n "$xml" ]; then
  grep -E "RETRIEVAL-EVAL" "$xml" | sed 's/^.*RETRIEVAL-EVAL /  /'
  grep -Eo 'AssertionError: [^"&]*' "$xml" | head -3 | sed 's/^/  GATE FAILED: /'
else
  echo "The eval did not run (compile error?). Re-run: ./gradlew :app:testDebugUnitTest --tests '*RetrievalEvalTest*' -Pvaniguru.retrievalEval" >&2
fi
echo "  Report: app/build/reports/retrieval-eval.md"
exit $status
