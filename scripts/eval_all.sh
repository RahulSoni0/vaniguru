#!/usr/bin/env bash
# The reliability gate (docs/KRD.md §11, §12): retrieval on the host, then speech recognition
# and answers on the emulator.
#   scripts/eval_all.sh                 both stages
#   SKIP_DEVICE=1 scripts/eval_all.sh   retrieval only (seconds, no emulator)
#   MIN_SCORE=0.9 scripts/eval_all.sh   device gate (mean per-question score), default 0.9
# Reports: app/build/reports/retrieval-eval.md and artifacts/eval-<time>.md
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

say "1. Retrieval eval (host, real pack, app's own retrieval code)"
"$ROOT/scripts/eval_retrieval.sh"

if [ "${SKIP_DEVICE:-0}" = "1" ]; then
  note "Device eval skipped (SKIP_DEVICE=1)."
  exit 0
fi

say "2. Speech-recognition eval (emulator, Sherpa-ONNX)"
require_device
python3 -I "$ROOT/tools/eval/run_stt_eval.py" --serial "$SERIAL" --max-cer "${MAX_CER:-0.15}"

say "3. Answer eval (emulator, real model)"
require_device
python3 -I "$ROOT/tools/eval/run_device_eval.py" --serial "$SERIAL" --min-score "${MIN_SCORE:-0.9}" ${EVAL_ONLY:+--only $EVAL_ONLY}
