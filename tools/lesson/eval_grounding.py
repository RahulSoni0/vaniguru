"""Groundedness of precomputed lesson scripts (LESSON_SPEC §11.2), English and Hindi scripts.

For every part with an authored script: each sentence outside the example span must share >= 50% of its content words
with the part's own chunk text, and no number may appear that is absent from the part's text. Hinglish scripts are not
scored here (Roman-script Hindi would need the glossary folding of VIVA_SPEC §6.2).
Extractive scripts are grounded by construction (they are the part's own sentences) and are only counted.
"""
from __future__ import annotations

import re
import sqlite3
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "viva"))
from common import PACK, repair_hindi, tokens  # noqa: E402

NUMWORDS = {"one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "point", "million",
            "equal", "equals", "divid", "divided", "square", "times", "plus", "remember", "याद", "रखिए"}  # spoken maths / recap cue


def main() -> int:
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    total = grounded = bad_numbers = 0
    rows = db.execute("SELECT grade, subject, chapter, k, first_id, last_id, script_en, script_hi, example_span, script_src "
                      "FROM lesson_segments WHERE script_src='authored'").fetchall()
    for g, s, c, k, lo, hi, en, hi_s, ex, src in rows:
        text = " ".join(t for (t,) in db.execute("SELECT text FROM chunks WHERE id BETWEEN ? AND ?", (lo, hi)))
        text = repair_hindi(text)[0]          # the pack's Hindi text has doubled matras (जन्ममभूमि)
        part_toks = set(tokens(text))
        part_nums = set(re.findall(r"\d+(?:\.\d+)?", text))
        examples = [e.strip() for e in (ex or "").split("|")]
        for script in (en, hi_s):
            if not script:
                continue
            for sent in re.split(r"(?<=[.?!।])\s+", script):
                if not sent.strip() or any(e and e in sent for e in examples):
                    continue
                if sent.rstrip().endswith("?"):
                    continue        # the hook: a rhetorical question that states no fact (LESSON_SPEC §5.1)
                st = [t for t in tokens(sent) if t not in NUMWORDS]
                if not st:
                    continue
                total += 1
                share = sum(t in part_toks for t in st) / len(st)
                grounded += share >= 0.5
                if share < 0.5:
                    print(f"  low ({share:.2f}) {g}|{s}|{c} part {k}: {sent[:110]}")
                missing = set(re.findall(r"\d+(?:\.\d+)?", sent)) - part_nums
                if missing:
                    bad_numbers += 1
                    print(f"  number not in part {missing}: {sent[:100]}")
    print(f"authored parts {len(rows)}: sentences {total}, grounded {grounded} ({100*grounded/max(1,total):.1f}%), "
          f"sentences with unsupported numbers {bad_numbers}")
    n_ex = db.execute("SELECT count(*) FROM lesson_segments WHERE script_src='extractive'").fetchone()[0]
    print(f"extractive parts {n_ex}: verbatim chapter sentences (grounded by construction)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
