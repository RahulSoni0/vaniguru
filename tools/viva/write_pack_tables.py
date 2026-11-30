"""Write the viva / lesson / answer-cache tables into the NCERT pack (additive; schema_version stays "1").

  1. backs the current pack up once to ncert_pack.v4.db (never overwritten afterwards);
  2. copies the v4 pack to a temporary file, adds the tables, verifies, renames it over ncert_pack.db.
Building from the v4 copy every time keeps the step idempotent and leaves the original chunks untouched.

Tables (docs/VIVA_SPEC.md §3.5, docs/LESSON_SPEC.md §4.3, plus two small additive helpers):
  viva_items       shipped items only (no needs_review / figure / activity / math_unsafe)
  lesson_segments  one row per lesson part
  lesson_chapters  per chapter: part count, check groups, the closing "What you have learnt" line
  answer_cache     short cited answers for in-text questions and printed definitions
meta: viva_version=1, lesson_version=1, answer_cache_version=1 (the app checks table presence + these keys).
"""
from __future__ import annotations

import json
import os
import re
import shutil
import sqlite3
import sys
from collections import Counter, defaultdict
from pathlib import Path

from common import PACK, ROOT, WORK, read_jsonl
from keyformat import validate_key

BACKUP = ROOT / "ncert_pack.v4.db"
SHIP_BLOCK = {"needs_review", "figure", "activity", "math_unsafe"}
# PM ruling V-8 (28 Nov 2026): the official key contradicts the textbook (keep413-q4, 'violet'),
# and the options are garbled by the two-column layout (keep404-q7). Never shipped.
DROP_UIDS = {"keep413-q4", "keep404-q7"}

SCHEMA = """
CREATE TABLE viva_items(
  id INTEGER PRIMARY KEY,
  grade INTEGER NOT NULL, subject TEXT NOT NULL, book TEXT NOT NULL, code TEXT NOT NULL, chapter INTEGER NOT NULL,
  language TEXT NOT NULL,
  source TEXT NOT NULL,            -- 'exercise' | 'intext' | 'exemplar'
  section TEXT NOT NULL, number TEXT NOT NULL, page INTEGER NOT NULL,
  type TEXT NOT NULL,              -- mcq | match | fill | tf | short | long
  stem TEXT NOT NULL, stem_spoken TEXT NOT NULL,
  options_json TEXT, pairs_json TEXT, answer_json TEXT, ref_answer TEXT, key_points_json TEXT,
  support TEXT NOT NULL, support_chunk INTEGER, concept TEXT, difficulty INTEGER NOT NULL,
  flags TEXT NOT NULL DEFAULT '', review TEXT NOT NULL,
  options_spoken_json TEXT,        -- additive: TTS forms of options when they differ from the printed text
  key_source TEXT NOT NULL,        -- additive: exemplar_official | authored | textbook_extractive
  uid TEXT NOT NULL                -- additive: build id, stable across rebuilds
);
CREATE INDEX viva_items_chapter ON viva_items(grade, subject, book, chapter);
CREATE TABLE lesson_segments(
  id INTEGER PRIMARY KEY,
  grade INTEGER NOT NULL, subject TEXT NOT NULL, book TEXT NOT NULL, chapter INTEGER NOT NULL,
  k INTEGER NOT NULL, n INTEGER NOT NULL, title TEXT NOT NULL, heading_no TEXT,
  first_id INTEGER NOT NULL, last_id INTEGER NOT NULL,
  key_points_json TEXT NOT NULL, digest_json TEXT NOT NULL,
  script_en TEXT, script_hinglish TEXT, script_hi TEXT, example_span TEXT,
  check_group INTEGER NOT NULL, check_item_ids TEXT, check_gen_json TEXT,
  minutes REAL NOT NULL,
  script_src TEXT NOT NULL         -- additive: 'authored' | 'extractive'
);
CREATE INDEX lesson_segments_chapter ON lesson_segments(grade, subject, book, chapter, k);
CREATE TABLE lesson_chapters(
  grade INTEGER NOT NULL, subject TEXT NOT NULL, book TEXT NOT NULL, chapter INTEGER NOT NULL,
  n INTEGER NOT NULL, groups INTEGER NOT NULL, summary_line TEXT,
  PRIMARY KEY(grade, subject, book, chapter)
);
CREATE TABLE answer_cache(
  id INTEGER PRIMARY KEY,
  grade INTEGER NOT NULL, subject TEXT NOT NULL, book TEXT NOT NULL, chapter INTEGER NOT NULL,
  language TEXT NOT NULL, kind TEXT NOT NULL,   -- intext | exercise | exemplar | definition
  question TEXT NOT NULL, question_key TEXT NOT NULL, answer TEXT NOT NULL,
  support TEXT NOT NULL, support_chunk INTEGER, item_id INTEGER
);
CREATE INDEX answer_cache_chapter ON answer_cache(grade, subject, book, chapter);
CREATE INDEX answer_cache_key ON answer_cache(question_key);
"""

TYPE_ORDER = {"tf": 0, "fill": 1, "mcq": 2, "match": 3, "short": 4, "long": 5}


def dumps(v) -> str | None:
    return None if v in (None, [], {}) else json.dumps(v, ensure_ascii=False, separators=(",", ":"))


def num_key(n: str) -> tuple:
    return tuple(int(x) if x.isdigit() else 0 for x in re.findall(r"\d+", n)) or (999,)


def main() -> int:
    if not BACKUP.exists():
        shutil.copy2(PACK, BACKUP)
        print(f"backup: {PACK.name} -> {BACKUP.name}")
    tmp = PACK.with_name(f"{PACK.name}.tmp-{os.getpid()}")
    shutil.copy2(BACKUP, tmp)
    base_size = BACKUP.stat().st_size
    items = [r for r in read_jsonl(WORK / "items.keyed.jsonl")
             if not set(r["flags"]) & SHIP_BLOCK and r["uid"] not in DROP_UIDS]
    bad = [(r["uid"], validate_key(r)) for r in items if validate_key(r)]
    if bad:
        print(f"dropping {len(bad)} items with malformed keys, e.g. {bad[:3]}")
        items = [r for r in items if not validate_key(r)]
    parts = read_jsonl(WORK / "lesson_plans.jsonl")
    chapters = read_jsonl(WORK / "lesson_chapters.jsonl")
    cache = read_jsonl(WORK / "answer_cache.jsonl")
    src_rank = {"intext": 0, "exercise": 1, "exemplar": 2}
    items.sort(key=lambda r: (r["grade"], r["subject"], r["book"], r["chapter"], src_rank[r["source"]], num_key(r["number"]), r["uid"]))
    db = sqlite3.connect(tmp, isolation_level=None)
    try:
        existing = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        valid_chunks = db.execute("SELECT min(id), max(id) FROM chunks").fetchone()
        assert not existing & {"viva_items", "lesson_segments", "lesson_chapters", "answer_cache"}, "backup already has tables"
        db.execute("PRAGMA journal_mode = OFF")
        db.executescript(SCHEMA)
        db.execute("BEGIN")
        uid_to_id: dict[str, int] = {}
        by_chapter: dict[tuple, list[tuple[int, dict]]] = defaultdict(list)
        for i, r in enumerate(items, start=1):
            uid_to_id[r["uid"]] = i
            db.execute(
                "INSERT INTO viva_items VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (i, r["grade"], r["subject"], r["book"], r["code"], r["chapter"], r["language"], r["source"],
                 r["section"], r["number"], int(r.get("page") or 0), r["type"], r["stem"], r.get("stem_spoken") or r["stem"],
                 dumps(r.get("options")), dumps(r.get("pairs")), dumps(r.get("answer")), r.get("ref_answer"),
                 dumps(r.get("key_points")), r["support"], r.get("support_chunk"), r.get("concept") or None,
                 int(r["difficulty"]), ",".join(r["flags"]), r.get("review", "auto"), dumps(r.get("options_spoken")),
                 r["key_source"], r["uid"]))
            by_chapter[(r["grade"], r["subject"], r["book"], r["chapter"])].append((i, r))
        # lesson parts + check links (NCERT items whose support sits inside the group's chunk range first)
        groups: dict[tuple, dict[int, list[int]]] = defaultdict(lambda: defaultdict(list))
        for p in parts:
            groups[(p["grade"], p["subject"], p["book"], p["chapter"])][p["check_group"]].append(p)
        links: dict[tuple, str] = {}
        stats: Counter = Counter()
        for key, gmap in groups.items():
            pool = by_chapter.get(key, [])
            used: set[int] = set()
            for g in sorted(gmap):
                ps = gmap[g]
                lo, hi = min(p["first_id"] for p in ps), max(p["last_id"] for p in ps)
                inside = [(i, r) for i, r in pool if r.get("support_chunk") and lo <= r["support_chunk"] <= hi and i not in used]
                inside.sort(key=lambda x: (x[1]["source"] != "intext", TYPE_ORDER.get(x[1]["type"], 9), x[1]["difficulty"]))
                chosen = [i for i, _ in inside[:3]]
                if not chosen:
                    rest = [(i, r) for i, r in pool if i not in used]
                    rest.sort(key=lambda x: (TYPE_ORDER.get(x[1]["type"], 9), x[1]["difficulty"]))
                    chosen = [i for i, _ in rest[:2]]
                    stats["groups_check_from_chapter"] += bool(chosen)
                else:
                    stats["groups_check_in_range"] += 1
                stats["groups_no_check"] += not chosen
                stats["groups"] += 1
                used.update(chosen)
                links[(key, g)] = ",".join(map(str, chosen)) if chosen else None
        for j, p in enumerate(parts, start=1):
            key = (p["grade"], p["subject"], p["book"], p["chapter"])
            last_in_group = p["k"] == max(x["k"] for x in groups[key][p["check_group"]])
            db.execute("INSERT INTO lesson_segments VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                       (j, p["grade"], p["subject"], p["book"], p["chapter"], p["k"], p["n"], p["title"], p.get("heading_no"),
                        p["first_id"], p["last_id"], dumps(p["key_points"]) or "[]", dumps(p["digest"]) or "[]",
                        p.get("script_en"), p.get("script_hinglish"), p.get("script_hi"), p.get("example_span"),
                        p["check_group"], links.get((key, p["check_group"])) if last_in_group else None, None,
                        float(p["minutes"]), p["script_src"]))
        for c in chapters:
            db.execute("INSERT INTO lesson_chapters VALUES (?,?,?,?,?,?,?)",
                       (c["grade"], c["subject"], c["book"], c["chapter"], c["n"], c["groups"], c.get("summary_line") or None))
        for j, r in enumerate(cache, start=1):
            db.execute("INSERT INTO answer_cache VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                       (j, r["grade"], r["subject"], r["book"], r["chapter"], r["language"], r["kind"], r["question"],
                        r["question_key"], r["answer"], r["support"], r.get("support_chunk"),
                        uid_to_id.get(r.get("item_uid")) if r.get("item_uid") else None))
        for k, v in (("viva_version", "1"), ("lesson_version", "1"), ("answer_cache_version", "1"),
                     ("viva_items", str(len(items))), ("lesson_segments", str(len(parts)))):
            db.execute("INSERT OR REPLACE INTO meta(key, value) VALUES (?, ?)", (k, v))
        db.execute("COMMIT")
        db.execute("VACUUM")
        assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
        assert db.execute("SELECT value FROM meta WHERE key='schema_version'").fetchone()[0] == "1"
    finally:
        db.close()
    with open(tmp, "rb") as fh:
        os.fsync(fh.fileno())
    os.replace(tmp, PACK)
    size = PACK.stat().st_size
    print(f"pack: {len(items)} viva items, {len(parts)} lesson parts, {len(cache)} cached answers")
    print(f"size: {base_size/1e6:.1f} MB -> {size/1e6:.1f} MB (+{(size-base_size)/1e6:.1f} MB)")
    print(dict(stats))
    return 0


if __name__ == "__main__":
    sys.exit(main())
