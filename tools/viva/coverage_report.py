"""Coverage + size report for the shipped tables (VIVA_SPEC §3.6/§11.1, LESSON_SPEC §11.1). Prints markdown."""
from __future__ import annotations

import json
import sqlite3
import sys
from collections import Counter, defaultdict

from common import PACK, ROOT


def main() -> int:
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    chapters = db.execute("SELECT grade, subject, book, chapter, language FROM chunks GROUP BY grade, subject, book, chapter").fetchall()
    n_items = Counter((g, s, b, c) for g, s, b, c in db.execute("SELECT grade, subject, book, chapter FROM viva_items"))
    obj = Counter((g, s, b, c) for g, s, b, c in db.execute(
        "SELECT grade, subject, book, chapter FROM viva_items WHERE type IN ('mcq','fill','tf','match')"))
    stat = defaultdict(lambda: [0, 0, 0, 0, 0])
    for g, s, b, c, lang in chapters:
        k = (g, s, b, c)
        for key in ("All", s, f"lang={lang}", f"class {g}"):
            st = stat[key]
            st[0] += 1
            st[1] += n_items[k] >= 1
            st[2] += n_items[k] >= 3
            st[3] += n_items[k] >= 5
            st[4] += obj[k] >= 1
    core = [(g, s, b, c) for g, s, b, c, _ in chapters if g in (9, 10) and s in ("Science", "Mathematics", "Social Science")]
    print("| Group | Chapters | >= 1 item | >= 3 items | >= 5 items | >= 1 objective |")
    print("|---|---|---|---|---|---|")
    order = sorted(stat.items(), key=lambda kv: (kv[0] != "All", not kv[0].startswith("class"), -kv[1][0]))
    for key, (n, a1, a3, a5, o1) in order:
        if n < 5 and key != "All":
            continue
        print(f"| {key} | {n} | {a1} ({100*a1/n:.0f}%) | {a3} ({100*a3/n:.0f}%) | {a5} ({100*a5/n:.0f}%) | {o1} ({100*o1/n:.0f}%) |")
    c5 = sum(n_items[k] >= 5 for k in core)
    print(f"\nClass 9-10 Science/Maths/Social Science chapters with >= 5 items: {c5}/{len(core)} ({100*c5/len(core):.0f}%)")
    print("\nItems by type and key source:")
    for row in db.execute("SELECT key_source, type, count(*) FROM viva_items GROUP BY 1, 2 ORDER BY 1, 2"):
        print("  ", row)
    print("\nItems by source:", dict(db.execute("SELECT source, count(*) FROM viva_items GROUP BY 1").fetchall()))
    # lessons
    parts = db.execute("SELECT n, script_src, minutes, check_item_ids, heading_no, k FROM lesson_segments").fetchall()
    per = Counter(r[0] for r in db.execute("SELECT n FROM lesson_chapters"))
    print("\nLesson parts:", len(parts), "chapters:", sum(per.values()), "parts/chapter:", sorted(per.items()))
    print("script_src:", Counter(p[1] for p in parts))
    groups = db.execute("SELECT count(*), sum(check_item_ids IS NOT NULL) FROM lesson_segments s WHERE k = (SELECT max(k) FROM "
                        "lesson_segments t WHERE t.grade=s.grade AND t.subject=s.subject AND t.book=s.book AND t.chapter=s.chapter "
                        "AND t.check_group=s.check_group)").fetchone()
    print(f"check groups: {groups[0]}, with an NCERT check item: {groups[1]}")
    mins = [p[2] for p in parts]
    print(f"minutes per part: median {sorted(mins)[len(mins)//2]:.2f}, min {min(mins):.2f}, max {max(mins):.2f}")
    print("answer cache:", dict(db.execute("SELECT kind, count(*) FROM answer_cache GROUP BY 1").fetchall()))
    sizes = dict(db.execute("SELECT name, sum(pgsize) FROM dbstat GROUP BY name").fetchall())
    for t in ("viva_items", "lesson_segments", "lesson_chapters", "answer_cache"):
        idx = sum(v for k, v in sizes.items() if k.startswith(t) and k != t)
        print(f"size {t}: {(sizes.get(t, 0) + idx)/1e6:.2f} MB")
    base = (ROOT / "ncert_pack.v4.db").stat().st_size
    print(f"pack: {base/1e6:.1f} MB -> {PACK.stat().st_size/1e6:.1f} MB")
    return 0


if __name__ == "__main__":
    sys.exit(main())
