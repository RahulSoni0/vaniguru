#!/usr/bin/env python3
"""Download the NCERT chapter PDFs listed in catalog.json. Resumable and polite.

Files land in ~/vaniguru-models/ncert/pdf/<code>/<code><NN>.pdf (outside the Git repository).
A chapter that is already on disk with a valid PDF header is skipped, so re-running after an
interruption only fetches what is missing.

Usage:  python3 ncert_fetch.py [--dest DIR] [--workers 3] [--only CODE ...]
"""
import argparse
import concurrent.futures
import json
import os
import subprocess
import sys
import threading
import time
from pathlib import Path

BASE = "https://ncert.nic.in/textbook/pdf/"
USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/126 Safari/537.36"
CATALOG = Path(__file__).with_name("catalog.json")
DEFAULT_DEST = Path(os.environ.get("VANIGURU_MODELS", Path.home() / "vaniguru-models")) / "ncert" / "pdf"

_lock = threading.Lock()
_stats = {"ok": 0, "skipped": 0, "missing": 0, "failed": 0, "bytes": 0}


def is_pdf(path: Path) -> bool:
    try:
        with path.open("rb") as handle:
            return handle.read(5) == b"%PDF-"
    except OSError:
        return False


def fetch(code: str, chapter: int, dest: Path) -> str:
    name = f"{code}{chapter:02d}.pdf"
    target = dest / code / name
    if target.exists() and target.stat().st_size > 1024 and is_pdf(target):
        return "skipped"

    target.parent.mkdir(parents=True, exist_ok=True)
    partial = target.with_suffix(".part")
    # curl rather than urllib: it uses the system certificate store (Python's own store fails
    # verification on some corporate networks) and can resume, which matters because the NCERT
    # server regularly closes connections part-way through a file.
    command = [
        "curl", "--silent", "--show-error", "--location", "--fail",
        "--user-agent", USER_AGENT,
        "--retry", "8", "--retry-all-errors", "--retry-delay", "2",
        "--continue-at", "-", "--max-time", "600",
        "--output", str(partial), BASE + name,
    ]
    for attempt in range(3):
        result = subprocess.run(command, capture_output=True, text=True)
        if result.returncode == 0:
            break
        if result.returncode == 22 and "404" in result.stderr:
            partial.unlink(missing_ok=True)
            return "missing"
        time.sleep(3 + attempt * 5)
    else:
        return "failed"

    # NCERT answers a missing chapter with an HTML page and status 200.
    if not is_pdf(partial):
        partial.unlink(missing_ok=True)
        return "missing"
    size = partial.stat().st_size
    partial.replace(target)
    with _lock:
        _stats["bytes"] += size
    return "ok"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--dest", type=Path, default=DEFAULT_DEST)
    parser.add_argument("--workers", type=int, default=3, help="parallel downloads (keep this small)")
    parser.add_argument("--only", nargs="*", help="book codes to fetch, default all")
    args = parser.parse_args()

    books = json.loads(CATALOG.read_text(encoding="utf-8"))
    if args.only:
        books = [b for b in books if b["code"] in set(args.only)]
    jobs = [(b["code"], n) for b in books for n in range(1, b["chapters"] + 1)]
    print(f"{len(books)} books, {len(jobs)} chapters -> {args.dest}", flush=True)

    failed: list[str] = []
    done = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, min(args.workers, 6))) as pool:
        futures = {pool.submit(fetch, code, n, args.dest): (code, n) for code, n in jobs}
        for future in concurrent.futures.as_completed(futures):
            code, n = futures[future]
            result = future.result()
            _stats[result] += 1
            if result == "failed":
                failed.append(f"{code}{n:02d}")
            done += 1
            if done % 50 == 0 or done == len(jobs):
                print(
                    f"  {done}/{len(jobs)}  new={_stats['ok']} skipped={_stats['skipped']} "
                    f"missing={_stats['missing']} failed={_stats['failed']}  "
                    f"{_stats['bytes'] / 1e6:.0f} MB",
                    flush=True,
                )

    if failed:
        print("Failed (re-run to retry): " + " ".join(sorted(failed)))
    print(json.dumps(_stats))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
