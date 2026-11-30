"""Tests for ncert_build_pack.py (docs/KRD.md §10.2 and §10.8, PACK row).

Run with the project virtualenv:
  tools/.venv/bin/python -m unittest discover -s tools/ncert -p 'test_*.py'

Everything here works on synthetic chapters built in memory or in a temporary directory; no
NCERT text and no network are needed.
"""
from __future__ import annotations

import contextlib
import io
import json
import os
import sqlite3
import struct
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import ncert_build_pack as pack  # noqa: E402

SENTENCES = [
    "Sound is a form of energy that produces the sensation of hearing in our ears.",
    "It is produced when an object vibrates and sets the particles of the medium around it in motion.",
    "The particles do not travel all the way from the vibrating object to the ear.",
    "Each particle pushes the one next to it and then returns to its own place.",
    "A wave is a disturbance that moves through a medium when its particles set their neighbours in motion.",
    "Sound waves need a material medium such as air, water or steel, so they are called mechanical waves.",
    "The number of oscillations in one second is called the frequency of the wave.",
    "The pitch of a sound depends on its frequency, and the loudness depends on its amplitude.",
    "The speed of sound is greatest in solids and least in gases at the same temperature.",
    "When sound meets a hard wall it bounces back, and the sound we then hear is called an echo.",
]


def prose(paragraphs: int, sentences_each: int = 5, offset: int = 0) -> list[str]:
    """Deterministic English paragraphs; every sentence is unique so order can be checked."""
    out = []
    number = offset
    for _ in range(paragraphs):
        parts = []
        for _ in range(sentences_each):
            base = SENTENCES[number % len(SENTENCES)]
            parts.append(f"In observation {number + 1} we noted this. {base}" if number % 3 == 0 else
                         base.replace("sound", f"sound in case {number + 1}", 1).replace("Sound", f"Sound in case {number + 1}", 1))
            number += 1
        out.append(" ".join(parts))
    return out


def wrap(paragraph: str, width: int = 70) -> list[str]:
    """Typeset one paragraph: wrapped lines end in a space, the last line does not."""
    words = paragraph.split(" ")
    lines, current = [], ""
    for word in words:
        if current and len(current) + 1 + len(word) > width:
            lines.append(current + " ")
            current = word
        else:
            current = f"{current} {word}" if current else word
    lines.append(current)
    return lines


def page_text(header: str, paragraphs: list[str], number: int) -> str:
    lines = [header]
    for paragraph in paragraphs:
        lines.extend(wrap(paragraph))
    lines.append(str(number))
    lines.append("Reprint 2025-26")
    return "\n".join(lines)


def chapter(code: str = "iesc1", number: int = 11, grade: int = 9, subject: str = "Science",
            book: str = "Science", language: str = "en", title: str = "SOUND",
            pages: int = 6, paragraphs_per_page: int = 3) -> dict:
    texts = []
    for index in range(pages):
        body = prose(paragraphs_per_page, offset=index * paragraphs_per_page * 5)
        text = page_text(book.upper(), body, 127 + index)
        if index == 0:
            text = f"Chapter {number}\n{title}\n" + text
        texts.append(text)
    return {"code": code, "chapter": number, "grade": grade, "subject": subject, "book": book,
            "language": language, "pages": texts}


HINDI_SENTENCES = [
    "ध्वनि ऊर्जा का एक रूप है जो हमारे कानों में सुनने की अनुभूति पैदा करती है।",
    "जब कोई वस्तु कंपन करती है तो वह अपने आस पास के माध्यम के कणों को गति में ला देती है।",
    "यह कण अपने पास के कण को धक्का देता है और फिर अपनी जगह पर लौट आता है।",
    "ध्वनि को चलने के लिए हवा या पानी जैसे किसी माध्यम की आवश्यकता होती है।",
    "एक सेकंड में होने वाले कंपनों की संख्या को तरंग की आवृत्ति कहते हैं।",
    "ध्वनि की चाल ठोस में सबसे अधिक और गैस में सबसे कम होती है।",
]


def hindi_chapter(pages: int = 4) -> dict:
    texts = []
    for index in range(pages):
        paragraphs = [" ".join(HINDI_SENTENCES[(index + k + j) % len(HINDI_SENTENCES)] for j in range(5))
                      for k in range(3)]
        texts.append(page_text("विज्ञान", paragraphs, 40 + index))
    return {"code": "ihvg1", "chapter": 3, "grade": 9, "subject": "Hindi", "book": "Kshitij",
            "language": "hi", "pages": texts}


class CleaningTest(unittest.TestCase):
    def setUp(self) -> None:
        self.result = pack.process_chapter(chapter())
        self.text = "\n".join(self.result.chunks)

    def test_chapter_is_accepted_and_chunked(self) -> None:
        self.assertIsNone(self.result.rejected)
        self.assertGreater(len(self.result.chunks), 3)

    def test_running_headers_and_stamps_are_dropped(self) -> None:
        self.assertNotIn("Reprint", self.text)
        self.assertNotIn("2025-26", self.text)
        self.assertNotIn("SCIENCE", self.text)
        for number in range(127, 133):
            self.assertNotRegex(self.text, rf"(?<!\d){number}(?!\d)")

    def test_stamp_and_page_number_lines_are_noise(self) -> None:
        for line in ("Reprint 2025-26", "Rationalised 2023-24", "2025-26", "127", "(12)", "xiv", "Chapter 11"):
            self.assertTrue(pack.is_noise_line(line), line)
        self.assertFalse(pack.is_noise_line("Sound is a form of energy."))

    def test_line_breaks_are_dehyphenated_and_whitespace_collapsed(self) -> None:
        lines = [pack.Line("Sound is produced by a vibra-", True, 0),
                 pack.Line("ting    object and it travels as a wave", True, 0),
                 pack.Line("through the medium.", False, 0)]
        paragraphs = pack.lines_to_paragraphs(lines)
        self.assertEqual(paragraphs, ["Sound is produced by a vibrating object and it travels as a wave through the medium."])

    def test_wrapped_lines_are_joined_into_sentences(self) -> None:
        self.assertIn(SENTENCES[4], self.text)
        self.assertNotIn("  ", self.text)

    def test_paragraph_breaks_survive_inside_a_chunk(self) -> None:
        self.assertTrue(any("\n" in chunk for chunk in self.result.chunks))


class TitleTest(unittest.TestCase):
    def test_title_comes_from_the_heading_on_the_first_page(self) -> None:
        self.assertEqual(pack.process_chapter(chapter(title="SOUND")).title.casefold(), "sound")

    def test_title_of_several_words(self) -> None:
        result = pack.process_chapter(chapter(title="Motion and Measurement of Distances", number=4))
        self.assertEqual(result.title.casefold(), "motion and measurement of distances")

    def test_title_is_not_the_book_name_or_a_stamp(self) -> None:
        title = pack.process_chapter(chapter()).title
        self.assertNotIn(title.casefold(), ("science", "reprint 2025-26", "chapter 11"))

    def test_fallback_when_nothing_looks_like_a_heading(self) -> None:
        record = chapter()
        record["pages"] = ["\n".join(line for paragraph in prose(3, offset=i * 15) for line in wrap(paragraph))
                           for i in range(4)]
        result = pack.process_chapter(record)
        self.assertIsNone(result.rejected)
        self.assertEqual(result.title, "Chapter 11")

    def test_detect_title_reports_fallback_for_empty_pages(self) -> None:
        title, _ = pack.detect_title([[]], 7, "Science", "Science", "en")
        self.assertEqual(title, "Chapter 7")


class RejectionTest(unittest.TestCase):
    def test_too_short(self) -> None:
        record = chapter()
        record["pages"] = ["Chapter 11\nSOUND\nSound is a form of energy."]
        self.assertEqual(pack.process_chapter(record).rejected, "too_short")

    def test_no_pages(self) -> None:
        record = chapter()
        record["pages"] = []
        self.assertEqual(pack.process_chapter(record).rejected, "too_short")

    def test_private_use_and_replacement_characters(self) -> None:
        record = chapter()
        record["pages"] = ["\n".join("� �" * 6 for _ in range(30))]
        self.assertEqual(pack.process_chapter(record).rejected, "garbled")

    def test_legacy_font_hindi_extracts_as_latin_and_is_rejected(self) -> None:
        record = hindi_chapter()
        gibberish = "èofu ÅtkZ dk ,d :i gS tks gekjs dkuksa esa lquus dh vuqHkwfr iSnk djrh gSA "
        record["pages"] = ["\n".join(gibberish * 2 for _ in range(25)) for _ in range(3)]
        result = pack.process_chapter(record)
        self.assertEqual(result.rejected, "legacy_hindi_font")
        self.assertEqual(result.chunks, [])

    def test_real_devanagari_is_accepted(self) -> None:
        result = pack.process_chapter(hindi_chapter())
        self.assertIsNone(result.rejected)
        self.assertEqual(result.language, "hi")
        self.assertTrue(result.chunks)
        self.assertIn("ध्वनि", result.chunks[0])

    def test_reject_reason_is_none_for_real_english(self) -> None:
        text = "\n".join(prose(6))
        self.assertIsNone(pack.reject_reason(text, text, "en"))

    def test_rejections_are_logged_and_counted(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            text_dir = Path(folder) / "text"
            write_chapter(text_dir, chapter())
            short = chapter(number=12)
            short["pages"] = ["Too short."]
            write_chapter(text_dir, short)
            (text_dir / "iesc1" / "iesc113.json").write_text("{not json", encoding="utf-8")
            summary = pack.build(text_dir, Path(folder) / "pack.db", quiet=True)
            self.assertEqual(summary["files"], 3)
            self.assertEqual(summary["chapters"], 1)
            self.assertEqual(summary["rejected"], 2)
            self.assertEqual(summary["rejected_by_reason"], {"too_short": 1, "unreadable": 1})


class ChunkingTest(unittest.TestCase):
    def setUp(self) -> None:
        self.paragraphs = prose(12, sentences_each=6)
        self.chunks = pack.chunk_paragraphs(self.paragraphs)
        self.sentences = [s for p in self.paragraphs for s in pack.split_sentences(p)]

    def test_sizes(self) -> None:
        self.assertGreater(len(self.chunks), 4)
        for chunk in self.chunks[:-1]:
            self.assertLessEqual(len(chunk), pack.CHUNK_MAX, chunk)
            self.assertGreaterEqual(len(chunk), pack.CHUNK_FLOOR, chunk)
        self.assertLessEqual(len(self.chunks[-1]), pack.CHUNK_TAIL_MAX)
        average = sum(map(len, self.chunks)) / len(self.chunks)
        self.assertTrue(600 <= average <= 1000, average)

    def test_never_cut_mid_sentence(self) -> None:
        known = set(self.sentences)
        for chunk in self.chunks:
            pieces = [s for paragraph in chunk.split("\n") for s in pack.split_sentences(paragraph)]
            for piece in pieces:
                self.assertIn(piece, known)
            self.assertIn(chunk.rstrip()[-1], ".?!")

    def test_one_sentence_overlap(self) -> None:
        units = pack.chunk_units(self.paragraphs)
        for previous, following in zip(units, units[1:]):
            last = previous[-1]
            if len(last[0]) <= pack.OVERLAP_MAX and len(previous) >= 2:
                self.assertEqual(following[0], last)
                self.assertNotEqual(following[1], last)

    def test_every_sentence_is_kept_in_order(self) -> None:
        seen: list[str] = []
        for units in pack.chunk_units(self.paragraphs):
            for sentence, _ in units:
                if not seen or seen[-1] != sentence:
                    seen.append(sentence)
        self.assertEqual(seen, self.sentences)

    def test_sentence_splitting_keeps_decimals_and_abbreviations(self) -> None:
        text = "The speed is 3.5 m/s in Fig. 2 as Dr. Rao showed. It then falls to 1.2 m/s! Why? Nobody knew."
        self.assertEqual(pack.split_sentences(text), [
            "The speed is 3.5 m/s in Fig. 2 as Dr. Rao showed.", "It then falls to 1.2 m/s!", "Why?", "Nobody knew."])

    def test_devanagari_danda_ends_a_sentence(self) -> None:
        self.assertEqual(len(pack.split_sentences(" ".join(HINDI_SENTENCES[:3]))), 3)

    def test_exercise_and_number_chunks_are_skipped(self) -> None:
        exercise = ("Exercises 1. Fill in the blanks: sound travels fastest in ____ . 2. Match the following items "
                    "with the correct option. 3. State whether the statement is true or false. 4. Choose the correct "
                    "answer from the options given below and write it in your notebook for the teacher to check.")
        self.assertEqual(pack.low_value_reason(exercise), "exercise")
        table = " ".join(f"{n} {n * 2}.{n} {n * 7} m/s" for n in range(1, 60))
        self.assertIsNotNone(pack.low_value_reason(table))
        self.assertEqual(pack.low_value_reason("Too short to index."), "short")
        self.assertIsNone(pack.low_value_reason(self.chunks[0]))

    def test_chunking_is_deterministic(self) -> None:
        self.assertEqual(pack.chunk_paragraphs(self.paragraphs), self.chunks)
        self.assertEqual(pack.process_chapter(chapter()).chunks, pack.process_chapter(chapter()).chunks)


def write_chapter(text_dir: Path, record: dict) -> Path:
    folder = text_dir / record["code"]
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / f"{record['code']}{record['chapter']:02d}.json"
    path.write_text(json.dumps(record, ensure_ascii=False), encoding="utf-8")
    return path


class PackSchemaTest(unittest.TestCase):
    """The file the app's NcertPackStore opens: tables, columns, FTS layout and meta keys."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.folder = tempfile.TemporaryDirectory()
        root = Path(cls.folder.name)
        cls.text_dir = root / "text"
        write_chapter(cls.text_dir, chapter())
        write_chapter(cls.text_dir, chapter(number=12, title="WORK AND ENERGY", pages=4))
        write_chapter(cls.text_dir, chapter(code="hesc1", number=10, grade=8, title="SOUND", pages=4))
        write_chapter(cls.text_dir, hindi_chapter())
        (cls.text_dir / "iesc1" / "iesc114.json.part").write_text("{", encoding="utf-8")
        cls.previous_epoch = os.environ.get("SOURCE_DATE_EPOCH")
        os.environ["SOURCE_DATE_EPOCH"] = "1795000000"
        cls.out = root / "out" / "ncert_pack.db"
        cls.summary = pack.build(cls.text_dir, cls.out, quiet=True)
        cls.db = sqlite3.connect(f"file:{cls.out}?mode=ro", uri=True)

    @classmethod
    def tearDownClass(cls) -> None:
        cls.db.close()
        if cls.previous_epoch is None:
            os.environ.pop("SOURCE_DATE_EPOCH", None)
        else:
            os.environ["SOURCE_DATE_EPOCH"] = cls.previous_epoch
        cls.folder.cleanup()

    def columns(self, table: str) -> list[tuple[str, str, int, int]]:
        return [(name, kind, notnull, pk) for _, name, kind, notnull, _, pk in
                self.db.execute(f"PRAGMA table_info({table})")]

    def test_meta_table(self) -> None:
        self.assertEqual(self.columns("meta"), [("key", "TEXT", 0, 1), ("value", "TEXT", 1, 0)])
        meta = dict(self.db.execute("SELECT key, value FROM meta"))
        self.assertEqual(set(meta), {"schema_version", "built_at", "books", "chapters", "chunks", "avg_chunk_tokens"})
        self.assertEqual(meta["schema_version"], "1")
        self.assertEqual(meta["built_at"], time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(1795000000)))
        self.assertEqual(meta["books"], "3")
        self.assertEqual(meta["chapters"], "4")
        count = self.db.execute("SELECT count(*) FROM chunks").fetchone()[0]
        self.assertEqual(meta["chunks"], str(count))
        self.assertGreater(int(meta["avg_chunk_tokens"]), 100)
        for value in meta.values():
            self.assertIsInstance(value, str)

    def test_chunks_table(self) -> None:
        self.assertEqual(self.columns("chunks"), [
            ("id", "INTEGER", 0, 1), ("grade", "INTEGER", 1, 0), ("subject", "TEXT", 1, 0),
            ("book", "TEXT", 1, 0), ("code", "TEXT", 1, 0), ("chapter", "INTEGER", 1, 0),
            ("chapter_title", "TEXT", 1, 0), ("language", "TEXT", 1, 0), ("text", "TEXT", 1, 0)])
        ids = [row[0] for row in self.db.execute("SELECT id FROM chunks ORDER BY id")]
        self.assertEqual(ids, list(range(1, len(ids) + 1)))
        row = self.db.execute(
            "SELECT grade, subject, book, code, chapter, language FROM chunks WHERE code='iesc1' AND chapter=11 LIMIT 1"
        ).fetchone()
        self.assertEqual(row, (9, "Science", "Science", "iesc1", 11, "en"))
        self.assertEqual(self.db.execute("SELECT count(*) FROM chunks WHERE language='hi'").fetchone()[0] > 0, True)

    def test_every_chapter_has_contiguous_chunk_ids(self) -> None:
        """docs/REVAMP_SPEC.md §00.4.4: the viva reads a chapter's text by its id range."""
        rows = self.db.execute(
            "SELECT grade, subject, book, chapter, MIN(id), MAX(id), COUNT(*) FROM chunks "
            "GROUP BY grade, subject, book, chapter").fetchall()
        self.assertTrue(rows)
        for grade, subject, book, chapter_no, first, last, count in rows:
            self.assertEqual(last - first + 1, count, (grade, subject, book, chapter_no))

    def test_fts_table_is_fts4_over_chunks_with_unicode61(self) -> None:
        sql = self.db.execute("SELECT sql FROM sqlite_master WHERE name='chunks_fts'").fetchone()[0]
        normalised = " ".join(sql.split()).lower()
        self.assertIn("using fts4", normalised)
        self.assertIn('content="chunks"', normalised)
        self.assertIn("tokenize=unicode61", normalised)
        self.assertLess(normalised.index("text"), normalised.index("chapter_title"))
        self.assertLess(normalised.index("chapter_title"), normalised.index("subject"))
        self.assertNotIn("matchinfo=fts3", normalised)
        names = {row[0] for row in self.db.execute("SELECT name FROM sqlite_master")}
        self.assertLessEqual({"chunks_fts_docsize", "chunks_fts_stat", "chunks_fts_segdir"}, names)

    def test_fts_docid_is_the_chunk_id(self) -> None:
        rows = self.db.execute(
            "SELECT c.id, chunks_fts.docid, c.chapter_title FROM chunks_fts "
            "CROSS JOIN chunks AS c ON c.id = chunks_fts.docid WHERE chunks_fts MATCH ?", ('"echo"',)).fetchall()
        self.assertTrue(rows)
        for chunk_id, docid, _ in rows:
            self.assertEqual(chunk_id, docid)
            text = self.db.execute("SELECT text FROM chunks WHERE id=?", (chunk_id,)).fetchone()[0]
            self.assertIn("echo", text)
        indexed = self.db.execute("SELECT count(*) FROM chunks_fts_docsize").fetchone()[0]
        self.assertEqual(indexed, self.db.execute("SELECT count(*) FROM chunks").fetchone()[0])

    def test_matchinfo_pcnalx_has_the_layout_the_app_decodes(self) -> None:
        match = '"sound*" OR "frequenc*" OR "speed* of sound*"'
        total = self.db.execute("SELECT count(*) FROM chunks").fetchone()[0]
        blobs = [row[0] for row in self.db.execute(
            "SELECT matchinfo(chunks_fts, 'pcnalx') FROM chunks_fts WHERE chunks_fts MATCH ?", (match,))]
        self.assertTrue(blobs)
        phrases, columns = 3, 3
        for blob in blobs:
            self.assertEqual(len(blob), 4 * (3 + 2 * columns + 3 * columns * phrases))
            values = struct.unpack(f"<{len(blob) // 4}I", blob)
            self.assertEqual(values[:3], (phrases, columns, total))
            text_tokens, title_tokens, subject_tokens = values[6:9]
            self.assertGreater(text_tokens, 30)
            self.assertIn(title_tokens, range(1, 8))
            self.assertIn(subject_tokens, (1, 2))

    def test_title_and_subject_columns_are_searchable(self) -> None:
        titled = self.db.execute("SELECT count(*) FROM chunks_fts WHERE chunks_fts MATCH 'chapter_title:energy'").fetchone()[0]
        self.assertEqual(titled, self.db.execute("SELECT count(*) FROM chunks WHERE chapter=12").fetchone()[0])
        self.assertGreater(titled, 0)
        science = self.db.execute("SELECT count(*) FROM chunks_fts WHERE chunks_fts MATCH 'subject:science'").fetchone()[0]
        self.assertEqual(science, self.db.execute("SELECT count(*) FROM chunks WHERE subject='Science'").fetchone()[0])

    def test_devanagari_is_searchable(self) -> None:
        rows = self.db.execute("SELECT docid FROM chunks_fts WHERE chunks_fts MATCH ?", ('"ध्वनि"',)).fetchall()
        self.assertTrue(rows)

    def test_file_is_a_plain_rollback_journal_database(self) -> None:
        header = self.out.read_bytes()[:100]
        self.assertEqual(header[:16], b"SQLite format 3\x00")
        self.assertEqual(header[18:20], b"\x01\x01")      # 2 would mean WAL: unreadable when opened read-only
        self.assertEqual(self.db.execute("PRAGMA integrity_check").fetchone()[0], "ok")
        leftovers = [p.name for p in self.out.parent.iterdir() if p.name != self.out.name]
        self.assertEqual(leftovers, [])

    def test_half_written_files_are_ignored(self) -> None:
        self.assertEqual(self.summary["files"], 4)
        self.assertEqual(self.summary["rejected"], 0)

    def test_same_input_gives_the_same_pack(self) -> None:
        again = self.out.with_name("again.db")
        try:
            pack.build(self.text_dir, again, quiet=True)
            self.assertEqual(again.read_bytes(), self.out.read_bytes())
        finally:
            again.unlink(missing_ok=True)

    def test_stats_reads_the_pack_back(self) -> None:
        printed, errors = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(printed), contextlib.redirect_stderr(errors):
            self.assertEqual(pack.print_stats(self.out), 0)
            self.assertEqual(pack.print_stats(self.out.with_name("missing.db")), 1)
        self.assertIn("schema_version   1", printed.getvalue())
        self.assertIn("No pack at", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
