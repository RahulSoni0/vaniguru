"""Tests for the viva / lesson / answer-cache data build.

  tools/.venv/bin/python -m unittest discover -s tools/viva -p 'test_*.py'

Unit tests run anywhere. The pack tests run against ~/vaniguru-models/ncert/ncert_pack.db when it has the new tables
(skipped otherwise), and check the contract the app will read: VIVA_SPEC §3.5 and LESSON_SPEC §4.3.
"""
from __future__ import annotations

import json
import sqlite3
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / "lesson"))

import exemplar_items as ex  # noqa: E402
import extract_textbook as et  # noqa: E402
from common import PACK, RawLine, coverage, spoken, tokens  # noqa: E402
from keyformat import validate_key  # noqa: E402
from lexicon import contradictions_for, stt_variants  # noqa: E402

SHIP_BLOCK = {"needs_review", "figure", "activity", "math_unsafe"}


class ExemplarAnswers(unittest.TestCase):
    def test_mcq_key_letter_forms(self):
        self.assertEqual(ex.mcq_key("(b)"), 1)
        self.assertEqual(ex.mcq_key("c"), 2)
        self.assertEqual(ex.mcq_key("(iii)"), 2)
        self.assertEqual(ex.mcq_key("(a) Hint— only earth's field"), 0)
        self.assertIsNone(ex.mcq_key("Hint— Use the formula"))
        self.assertIsNone(ex.mcq_key("Myopia"))

    def test_answer_block_numbers_and_restart(self):
        block = ex.parse_answer_block(["1.", "(b)", "2.", "(a)", "15.", "Hint— Blue colour gets scattered", "the most.", "1.", "(c)"])
        self.assertEqual(block["1"], "(b)")
        self.assertEqual(block["2"], "(a)")
        self.assertEqual(block["15"], "Hint— Blue colour gets scattered the most.")
        self.assertEqual(block["1#"], "(c)")          # a restart never overwrites the first answer for "1"

    def test_block_signature(self):
        block = {"1": "(b)", "2": "(a)", "3": "c", "4": "The two will attract each other.", "5": "x"}
        self.assertEqual(ex.block_signature(block), (3, 5))

    def test_shift30_heading_decodes(self):
        self.assertEqual(ex.shift30("/WNVKRNG\x02%JQKEG\x023WGUVKQPU"), "Multiple Choice Questions")


class TextbookExtraction(unittest.TestCase):
    CH = type("Ch", (), {"code": "fecu1", "chapter": 4, "grade": 6, "subject": "Science", "book": "Curiosity",
                         "language": "en", "key": "fecu104"})()

    def item(self, stem, opts=(), section="Let us enhance our learning", parent=None):
        return {"number": "1", "stem": stem, "opts": [list(o) for o in opts], "page": 0, "section": section,
                "source": "exercise", "parent": parent, "pieces": [stem]}

    def test_fill_blank_repaired(self):
        f = et.finish(self.item("The materials that are attracted towards a magnet are called .", section="Fill in the blanks"), self.CH)
        self.assertEqual(f["type"], "fill")
        self.assertIn("____", f["stem"])

    def test_options_sorted_by_letter(self):
        f = et.finish(self.item("Which one of the following earthquake waves is more destructive?",
                                [("a", "P-waves"), ("c", "Surface waves"), ("b", "S-waves"), ("d", "None of the above")]), self.CH)
        self.assertEqual(f["type"], "mcq")
        self.assertEqual(f["options"], ["P-waves", "S-waves", "Surface waves", "None of the above"])

    def test_figure_and_activity_flagged(self):
        self.assertIn("figure", et.finish(self.item("Draw a schematic diagram of a circuit."), self.CH)["flags"])
        self.assertIn("activity", et.finish(self.item("Visit a nearby farm and interview the farmer."), self.CH)["flags"])

    def test_printed_answer_is_not_a_question(self):
        f = et.finish(self.item("False. The other pair of opposite sides may not be parallel.", section="True or false"), self.CH)
        self.assertIn("not_question", f["flags"])

    def test_sub_questions_read_as_options_are_exploded(self):
        it = self.item("Explain the following.", [("a", "Why is tungsten used for filaments?"), ("b", "Why are alloys used in heaters?")])
        parts = et.explode(it)
        self.assertEqual(len(parts), 2)
        self.assertTrue(all(p["parent"] == "Explain the following." for p in parts))

    def test_sections_detect_letter_spaced_heading(self):
        lines = [RawLine(0, t) for t in ["Some prose line that is long enough to be prose." for _ in range(10)]]
        lines += [RawLine(1, "EXERCISES"), RawLine(1, "1."), RawLine(1, "What is a magnet?")]
        secs = et.sections(lines)
        self.assertTrue(any(kind == "exercise" for kind, *_ in secs))


class Spoken(unittest.TestCase):
    def test_chemical_formula_spoken(self):
        s, unsafe = spoken("What happens when H2O is heated?", "Chemistry")
        self.assertIn("H 2 O", s)
        self.assertFalse(unsafe)

    def test_physics_formula_unsafe(self):
        self.assertTrue(spoken("Which term does not represent power: I2R or IR2?", "Physics")[1])
        self.assertTrue(spoken("Find tan–1 (x)", "Mathematics")[1])


class Lexicon(unittest.TestCase):
    def test_contradictions(self):
        self.assertIn("series", contradictions_for("connected in parallel"))
        self.assertEqual(contradictions_for("the voltmeter"), [])

    def test_stt_variants(self):
        self.assertIn("resistiviti", stt_variants("resistivity"))


class KeyFormat(unittest.TestCase):
    def test_good_open_item(self):
        row = {"type": "short", "stem": "How is a voltmeter connected?", "ref_answer": "In parallel across the two points.",
               "support": "The voltmeter is always connected in parallel.",
               "key_points": [{"t": "in parallel", "w": 1.0, "must": True, "alias": ["parallel"], "wrong": ["series"]}]}
        self.assertEqual(validate_key(row), [])

    def test_bad_items(self):
        self.assertIn("mcq index", validate_key({"type": "mcq", "options": ["a", "b", "c", "d"], "answer": {"index": 4}, "support": "x"}))
        self.assertIn("weights do not sum to 1", validate_key({
            "type": "short", "ref_answer": "x y", "support": "s",
            "key_points": [{"t": "a", "w": 0.5, "must": False, "alias": ["a"], "wrong": []}]}))
        self.assertIn("alias and wrong overlap", validate_key({
            "type": "short", "ref_answer": "x", "support": "s",
            "key_points": [{"t": "a", "w": 1, "must": True, "alias": ["series"], "wrong": ["series"]}]}))
        self.assertIn("fill blank count", validate_key({"type": "fill", "stem": "no blank", "answer": {"blanks": [["x"]]}, "support": "s"}))
        self.assertIn("match not a permutation", validate_key({"type": "match", "support": "s", "pairs": [
            {"l": "a", "r": "x"}, {"l": "b", "r": "x"}, {"l": "c", "r": "y"}]}))


class LessonHelpers(unittest.TestCase):
    def test_group_parts(self):
        import build_lesson_plans as lp
        self.assertEqual(lp.group_parts(3), [1, 1, 1])
        self.assertEqual(lp.group_parts(8), [1, 1, 2, 2, 3, 3, 4, 4])
        self.assertEqual(lp.group_parts(7), [1, 1, 2, 2, 3, 3, 3])
        self.assertEqual(lp.group_parts(12)[-1], 6)

    def test_caption_debris_rejected(self):
        import build_lesson_plans as lp
        self.assertFalse(lp.good_sentence("Electric bulb or A resistor of resistance R Variable Resistance or Rheostat V–I Graph", "en"))
        self.assertFalse(lp.good_sentence("Calculate the ratio of V to I for each pair of potential difference.", "en"))
        self.assertTrue(lp.good_sentence("A continuous and closed path of an electric current is called an electric circuit.", "en"))


def _pack():
    if not PACK.exists():
        return None
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    names = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if not {"viva_items", "lesson_segments", "answer_cache", "lesson_chapters"} <= names:
        db.close()
        return None
    return db


def _has_tables() -> bool:
    db = _pack()
    if db is None:
        return False
    db.close()
    return True


@unittest.skipIf(not _has_tables(), "pack without viva/lesson tables")
class PackTables(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.db = _pack()
        cls.chapters = {(g, s, b, c): (lo, hi) for g, s, b, c, lo, hi in cls.db.execute(
            "SELECT grade, subject, book, chapter, min(id), max(id) FROM chunks GROUP BY grade, subject, book, chapter")}

    @classmethod
    def tearDownClass(cls):
        cls.db.close()

    def test_meta_and_schema_version(self):
        meta = dict(self.db.execute("SELECT key, value FROM meta"))
        self.assertEqual(meta["schema_version"], "1")      # the current app keeps reading the pack
        for k in ("viva_version", "lesson_version", "answer_cache_version"):
            self.assertEqual(meta[k], "1")

    def test_indexes_exist(self):
        idx = {r[0] for r in self.db.execute("SELECT name FROM sqlite_master WHERE type='index'")}
        self.assertTrue({"viva_items_chapter", "lesson_segments_chapter", "answer_cache_chapter"} <= idx)

    def test_viva_items_contract(self):
        rows = self.db.execute("SELECT grade, subject, book, chapter, type, stem, options_json, answer_json, ref_answer, "
                               "key_points_json, support, support_chunk, flags, pairs_json, difficulty FROM viva_items").fetchall()
        self.assertGreater(len(rows), 500)
        for g, s, b, c, t, stem, o, a, ref, kp, sup, chunk, flags, pairs, diff in rows:
            self.assertIn((g, s, b, c), self.chapters, "every item joins a pack chapter")
            self.assertTrue(sup.strip())
            self.assertFalse(set(filter(None, flags.split(","))) & SHIP_BLOCK)
            self.assertTrue(1 <= diff <= 5)
            if chunk is not None:
                lo, hi = self.chapters[(g, s, b, c)]
                self.assertTrue(lo <= chunk <= hi, "support_chunk inside the chapter")
            row = {"type": t, "stem": stem, "options": json.loads(o) if o else [], "answer": json.loads(a) if a else None,
                   "ref_answer": ref, "key_points": json.loads(kp) if kp else None, "support": sup,
                   "pairs": json.loads(pairs) if pairs else None}
            self.assertEqual(validate_key(row), [], stem)

    def test_no_numericals_or_figures_shipped(self):
        self.assertEqual(self.db.execute("SELECT count(*) FROM viva_items WHERE type='numerical'").fetchone()[0], 0)
        self.assertEqual(self.db.execute(
            "SELECT count(*) FROM viva_items WHERE stem LIKE '%Fig.%' OR stem LIKE '%figure%' OR stem LIKE '%diagram%'").fetchone()[0], 0)

    def test_owner_example_chapter(self):
        n = self.db.execute("SELECT count(*), count(DISTINCT type) FROM viva_items WHERE grade=10 AND subject='Science' "
                            "AND chapter=11").fetchone()
        self.assertGreaterEqual(n[0], 15)
        self.assertGreaterEqual(n[1], 3)

    def test_lesson_parts_contract(self):
        by: dict = {}
        for row in self.db.execute("SELECT grade, subject, book, chapter, k, n, first_id, last_id, key_points_json, digest_json, "
                                   "script_en, script_hi, minutes, check_group FROM lesson_segments ORDER BY grade, subject, book, chapter, k"):
            by.setdefault(row[:4], []).append(row)
        self.assertEqual(len(by), len(self.chapters))
        for key, parts in by.items():
            lo, hi = self.chapters[key]
            n = parts[0][5]
            self.assertLessEqual(n, 12)
            self.assertEqual([p[4] for p in parts], list(range(1, n + 1)))
            prev_last = None
            for p in parts:
                first, last = p[6], p[7]
                self.assertTrue(lo <= first <= last <= hi)
                if prev_last is not None:
                    self.assertEqual(first, prev_last + 1, f"{key} parts are contiguous")
                prev_last = last
                for kpt in json.loads(p[8]):
                    self.assertTrue(first <= kpt["support_chunk"] <= last, "key point support inside the part")
                spans = json.loads(p[9])
                self.assertLessEqual(sum(e - s for _, s, e in spans), 2200 + 10 * len(spans))
                self.assertTrue(p[10] or p[11], "every part has a script")
                self.assertGreater(p[12], 0)

    def test_digest_spans_point_at_sentences(self):
        for first, digest in self.db.execute("SELECT first_id, digest_json FROM lesson_segments WHERE grade=10 AND chapter=11 "
                                             "AND subject='Science'"):
            for cid, s, e in json.loads(digest):
                text = self.db.execute("SELECT text FROM chunks WHERE id=?", (cid,)).fetchone()[0]
                piece = text[s:e]
                self.assertGreater(len(piece), 20)
                self.assertTrue(piece[0].isupper() or not piece[0].isalpha())

    def test_check_items_belong_to_the_chapter(self):
        for g, s, b, c, ids in self.db.execute("SELECT grade, subject, book, chapter, check_item_ids FROM lesson_segments "
                                               "WHERE check_item_ids IS NOT NULL"):
            for i in map(int, ids.split(",")):
                row = self.db.execute("SELECT grade, subject, book, chapter FROM viva_items WHERE id=?", (i,)).fetchone()
                self.assertEqual(row, (g, s, b, c))

    def test_answer_cache_cited(self):
        for g, s, b, c, ans, sup in self.db.execute("SELECT grade, subject, book, chapter, answer, support FROM answer_cache"):
            self.assertIn((g, s, b, c), self.chapters)
            self.assertTrue(ans.strip() and sup.strip())


if __name__ == "__main__":
    unittest.main()
