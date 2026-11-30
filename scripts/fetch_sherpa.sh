#!/usr/bin/env bash
# Fetch the pinned Sherpa-ONNX Android AAR into app/libs (it has no Maven artifact) and verify it.
# Models are separate: see docs/SHERPA_NOTES.md; flash_demo.sh pushes ~/vaniguru-models/sherpa.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"
VERSION="2.0.3"
SHA256="4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50"
DEST="$ROOT/app/libs/sherpa-onnx-$VERSION.aar"
CACHED="$MODEL_DIR/sherpa/aar/sherpa-onnx-$VERSION.aar"
mkdir -p "$(dirname "$DEST")"
if [ ! -f "$DEST" ]; then
  if [ -f "$CACHED" ]; then cp "$CACHED" "$DEST"
  else curl -L --fail --retry 4 -sS -o "$DEST" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VERSION/sherpa-onnx-$VERSION.aar"; fi
fi
echo "$SHA256  $DEST" | shasum -a 256 -c - || { rm -f "$DEST"; echo "Checksum mismatch, removed." >&2; exit 1; }
