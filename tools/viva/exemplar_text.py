"""Dump NCERT Exemplar PDFs to page text JSON (one file per PDF), using the pinned pymupdf.

Output: ~/vaniguru-models/ncert/exemplar_text/<code><NN|an>.json  {"file":..., "pages":[str,...]}
Deterministic and resumable: a PDF whose JSON is newer than it is skipped.
"""
from __future__ import annotations
import json, sys
from pathlib import Path
import subprocess
import fitz  # pymupdf==1.26.7 (tools/ncert/requirements.txt)
fitz.TOOLS.mupdf_display_errors(False)
SWIFT = Path(__file__).with_name("pdfkit_text.swift")

def pdfkit_pages(pdf: Path) -> list[str]:
    out = subprocess.run(["swift", str(SWIFT), str(pdf)], capture_output=True, check=True, timeout=600).stdout.decode("utf-8", "replace")
    return out.split("\f")


SRC = Path.home() / "vaniguru-models/ncert/exemplar/en"
OUT = Path.home() / "vaniguru-models/ncert/exemplar_text"

def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    n = 0
    failed: list[str] = []
    for pdf in sorted(SRC.glob("*/*/*.pdf")):
        dst = OUT / (pdf.stem + ".json")
        if dst.exists() and dst.stat().st_mtime >= pdf.stat().st_mtime:
            continue
        engine = "pymupdf"
        try:
            doc = fitz.open(pdf)
            pages = [p.get_text("text") for p in doc]
        except Exception:
            try:
                pages, engine = pdfkit_pages(pdf), "pdfkit"
            except Exception:
                failed.append(pdf.name)
                continue
        dst.write_text(json.dumps({"file": str(pdf.relative_to(SRC)), "engine": engine, "pages": pages}, ensure_ascii=False), encoding="utf-8")
        n += 1
    print(f"exemplar_text: wrote {n} files to {OUT}; unreadable: {failed or 'none'}")
    return 0

if __name__ == "__main__":
    sys.exit(main())
