"""Review / authoring queue (VIVA_SPEC §3.4 stage 5): clean NCERT items held back only because they have no key yet.

Writes ~/vaniguru-models/ncert/build/review_queue.csv (uid, chapter, type, stem, options, why held). Authoring a key for
one of these = adding a row to tools/viva/authored/<code><NN>.json (see jesc111.json for the format) and re-running.
"""
import csv
import sys
from collections import Counter

from common import WORK, read_jsonl

HARD = {"figure", "activity", "math_unsafe", "numerical", "proof", "refers", "table", "legacy_font", "fragment",
        "not_question", "length", "bad_options"}


def main() -> int:
    rows = [r for r in read_jsonl(WORK / "items.keyed.jsonl") if "needs_review" in r["flags"] and not set(r["flags"]) & HARD]
    with open(WORK / "review_queue.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["uid", "grade", "subject", "book", "chapter", "source", "type", "number", "stem", "options", "flags"])
        for r in rows:
            w.writerow([r["uid"], r["grade"], r["subject"], r["book"], r["chapter"], r["source"], r["type"], r["number"],
                        r["stem"], " | ".join(r.get("options") or []), ",".join(r["flags"])])
    print(f"review queue: {len(rows)} items; by type {Counter(r['type'] for r in rows)}; "
          f"by source {Counter(r['source'] for r in rows)}; chapters {len({(r['code'], r['chapter']) for r in rows})}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
