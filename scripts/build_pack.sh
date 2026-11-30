#!/usr/bin/env bash
# Build the NCERT class 6-12 content pack (docs/KRD.md §10.2) in one command:
# virtualenv (created if missing) → catalog → ingest → build → pack statistics.
#
#   scripts/build_pack.sh                 everything; the ingest downloads about 10 GB of PDFs,
#                                         one chapter at a time, and keeps only their text
#   SKIP_INGEST=1 scripts/build_pack.sh   no network: build from the text already extracted
#
# Overrides (environment variables):
#   VANIGURU_MODELS  host folder with weights and NCERT text  (default ~/vaniguru-models)
#   VANIGURU_PACK    where to write the pack                  (default $VANIGURU_MODELS/ncert/ncert_pack.db)
#   INGEST_WORKERS   parallel downloads                       (default 3; keep this small)
#
# The pack is pushed to the device by scripts/flash_demo.sh; it is never bundled in the APK.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

TOOLS="$ROOT/tools/ncert"
VENV="$ROOT/tools/.venv"
PY="$VENV/bin/python"
PACK="${VANIGURU_PACK:-$MODEL_DIR/ncert/ncert_pack.db}"
TEXT_DIR="$MODEL_DIR/ncert/text"
export VANIGURU_MODELS="$MODEL_DIR"

say "Python environment"
if [ ! -x "$PY" ]; then
  command -v python3 >/dev/null || { bad "python3 not found on PATH"; exit 1; }
  python3 -m venv "$VENV"
  "$PY" -m pip install --quiet --disable-pip-version-check -r "$TOOLS/requirements.txt"
  ok "created tools/.venv with the pinned requirements"
elif "$PY" -c 'import pymupdf' >/dev/null 2>&1; then
  ok "tools/.venv ($("$PY" --version 2>&1))"
else
  "$PY" -m pip install --quiet --disable-pip-version-check -r "$TOOLS/requirements.txt"
  ok "installed the pinned requirements into tools/.venv"
fi

if [ "${SKIP_INGEST:-0}" = "1" ]; then
  say "Catalog and ingest"
  note "skipped (SKIP_INGEST=1): building from the text already in $TEXT_DIR"
else
  say "Catalog"
  if [ -s "$TOOLS/catalog.json" ]; then
    ok "catalog.json ($("$PY" -c 'import json,sys; print(len(json.load(open(sys.argv[1]))))' "$TOOLS/catalog.json") books) — delete it to fetch NCERT's index again"
  else
    "$PY" "$TOOLS/ncert_catalog.py"
  fi
  say "Ingest (download each chapter, keep its text)"
  "$PY" "$TOOLS/ncert_ingest.py" --workers "${INGEST_WORKERS:-3}"
fi

chapters="$(find "$TEXT_DIR" -name '*.json' 2>/dev/null | wc -l | tr -d ' ')"
if [ "$chapters" -eq 0 ]; then
  bad "No extracted text in $TEXT_DIR. Run without SKIP_INGEST=1 first."
  exit 1
fi

say "Build ($chapters chapters)"
"$PY" "$TOOLS/ncert_build_pack.py" --text-dir "$TEXT_DIR" --out "$PACK" --quiet

say "Pack statistics"
"$PY" "$TOOLS/ncert_build_pack.py" --stats --out "$PACK"
note "Next: scripts/flash_demo.sh pushes it to files/ncert/ncert_pack.db on the device."
