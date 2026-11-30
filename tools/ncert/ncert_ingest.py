#!/usr/bin/env python3
"""Fetch every NCERT chapter in catalog.json and keep only its extracted text.

For each chapter: download the PDF (ncert_fetch.fetch), pull the text of every page with
PyMuPDF, write ~/vaniguru-models/ncert/text/<code>/<code><NN>.json, then delete the PDF.
The PDFs for classes 6-12 total roughly 10 GB; the text is a few tens of MB, so nothing
large stays on disk. Re-running skips chapters whose text already exists.

Output per chapter:
  {"code", "chapter", "grade", "subject", "book", "language", "pages": ["page 1 text", ...]}

Run with the project virtualenv (tools/.venv), which has PyMuPDF pinned in requirements.txt:
  tools/.venv/bin/python tools/ncert/ncert_ingest.py [--workers 3] [--only CODE ...] [--keep-pdfs]
"""
import argparse
import concurrent.futures
import json
import os
import sys
from pathlib import Path

import pymupdf

sys.path.insert(0, str(Path(__file__).parent))
import ncert_fetch  # noqa: E402

ROOT = Path(os.environ.get("VANIGURU_MODELS", Path.home() / "vaniguru-models")) / "ncert"
PDF_DIR = ROOT / "pdf"
TEXT_DIR = ROOT / "text"


def extract_pages(pdf: Path) -> list[str]:
    with pymupdf.open(pdf) as document:
        return [page.get_text("text") for page in document]


def ingest(book: dict, chapter: int, keep_pdfs: bool) -> str:
    code = book["code"]
    out = TEXT_DIR / code / f"{code}{chapter:02d}.json"
    if out.exists() and out.stat().st_size > 0:
        return "skipped"

    pdf = PDF_DIR / code / f"{code}{chapter:02d}.pdf"
    status = ncert_fetch.fetch(code, chapter, PDF_DIR)
    if status in ("missing", "failed"):
        return status

    try:
        pages = extract_pages(pdf)
    except Exception as error:  # a damaged PDF must not stop the whole run
        print(f"  unreadable {pdf.name}: {error}", flush=True)
        pdf.unlink(missing_ok=True)
        return "failed"

    out.parent.mkdir(parents=True, exist_ok=True)
    record = {
        "code": code,
        "chapter": chapter,
        "grade": book["grade"],
        "subject": book["subject"],
        "book": book["title"],
        "language": book["language"],
        "pages": pages,
    }
    partial = out.with_suffix(".part")
    partial.write_text(json.dumps(record, ensure_ascii=False), encoding="utf-8")
    partial.replace(out)
    if not keep_pdfs:
        pdf.unlink(missing_ok=True)
    return "ok"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--only", nargs="*", help="book codes to ingest, default all")
    parser.add_argument("--keep-pdfs", action="store_true")
    args = parser.parse_args()

    books = json.loads(ncert_fetch.CATALOG.read_text(encoding="utf-8"))
    if args.only:
        books = [b for b in books if b["code"] in set(args.only)]
    jobs = [(b, n) for b in books for n in range(1, b["chapters"] + 1)]
    print(f"{len(books)} books, {len(jobs)} chapters -> {TEXT_DIR}", flush=True)

    counts = {"ok": 0, "skipped": 0, "missing": 0, "failed": 0}
    failed: list[str] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, min(args.workers, 6))) as pool:
        futures = {pool.submit(ingest, b, n, args.keep_pdfs): (b["code"], n) for b, n in jobs}
        for done, future in enumerate(concurrent.futures.as_completed(futures), start=1):
            code, n = futures[future]
            result = future.result()
            counts[result] += 1
            if result == "failed":
                failed.append(f"{code}{n:02d}")
            if done % 50 == 0 or done == len(jobs):
                print(f"  {done}/{len(jobs)}  {json.dumps(counts)}", flush=True)

    if failed:
        print("Failed (re-run to retry): " + " ".join(sorted(failed)))
    print("DONE " + json.dumps(counts), flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
