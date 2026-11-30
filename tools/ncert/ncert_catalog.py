#!/usr/bin/env python3
"""Build tools/ncert/catalog.json from NCERT's public textbook index.

NCERT publishes every textbook as per-chapter PDFs. The index page
(https://ncert.nic.in/textbook.php) carries a JavaScript table mapping class and subject to
a book code and chapter range, for example `textbook.php?iesc1=0-13` (class 9 Science,
chapters 1..13 at https://ncert.nic.in/textbook/pdf/iesc101.pdf ... iesc113.pdf).

Book codes read as <class letter><medium><subject><volume>: f..l are classes 6..12 and the
second letter is the medium (e = English, h = Hindi). Most of the ~800 entries for classes
6-12 are regional-language translations of the same books, so this keeps:

  * every English-medium book, all subjects
  * the Hindi-subject readers (kept by the extractor only if their text is real Unicode)

Usage:  python3 ncert_catalog.py [--html saved_textbook.html]
"""
import argparse
import json
import re
import sys
import urllib.request
from pathlib import Path

INDEX_URL = "https://ncert.nic.in/textbook.php"
USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/126 Safari/537.36"
OUT = Path(__file__).with_name("catalog.json")

BLOCK = re.compile(
    r'tclass\.value\s*==\s*(\d+)\s*\)\s*&&\s*\(\s*document\.test\.tsubject\.options\[sind\]\.text\s*==\s*"([^"]+)"'
)
BOOK_TEXT = re.compile(r'tbook\.options\[(\d+)\]\.text\s*=\s*"([^"]*)"')
BOOK_VALUE = re.compile(r'tbook\.options\[(\d+)\]\.value\s*=\s*"textbook\.php\?([a-z0-9]+)=(\d+)-(\d+)"')
ENGLISH_MEDIUM = re.compile(r"[f-l]e[a-z]{2}\d")


def parse(html: str) -> list[dict]:
    # Drop commented-out JavaScript so withdrawn books are not picked up.
    html = "\n".join(line for line in html.split("\n") if not line.strip().startswith("//"))
    blocks = list(BLOCK.finditer(html))
    books: dict[str, dict] = {}
    for current, following in zip(blocks, blocks[1:] + [None]):
        end = following.start() if following else current.end() + 6000
        segment = html[current.end():end]
        titles = dict(BOOK_TEXT.findall(segment))
        grade = int(current.group(1))
        subject = current.group(2).strip()
        for index, code, _first, last in BOOK_VALUE.findall(segment):
            if not 6 <= grade <= 12 or code in books or int(last) < 1:
                continue
            is_english = bool(ENGLISH_MEDIUM.fullmatch(code))
            is_hindi_reader = subject == "Hindi" and bool(re.fullmatch(r"[f-l]h[a-z]{2}\d", code))
            if not (is_english or is_hindi_reader):
                continue
            books[code] = {
                "code": code,
                "grade": grade,
                "subject": subject,
                "title": " ".join(titles.get(index, "").split()),
                "chapters": int(last),
                "language": "en" if is_english else "hi",
            }
    return sorted(books.values(), key=lambda b: (b["grade"], b["subject"], b["code"]))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--html", help="use a saved copy of textbook.php instead of fetching it")
    args = parser.parse_args()

    if args.html:
        html = Path(args.html).read_text(encoding="utf-8", errors="replace")
    else:
        request = urllib.request.Request(INDEX_URL, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(request, timeout=60) as response:
            html = response.read().decode("utf-8", errors="replace")

    books = parse(html)
    if len(books) < 100:
        print(f"Only {len(books)} books parsed; the index page layout has probably changed.", file=sys.stderr)
        return 1
    OUT.write_text(json.dumps(books, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    chapters = sum(b["chapters"] for b in books)
    print(f"{len(books)} books, {chapters} chapters -> {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
