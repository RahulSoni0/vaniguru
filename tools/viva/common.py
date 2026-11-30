"""Shared helpers for the viva / lesson / answer-cache data build (docs/VIVA_SPEC.md, docs/LESSON_SPEC.md).

Mac-only build code. Standard library plus the pack builder's own helpers (tools/ncert/ncert_build_pack.py):
page repair (glyph-shifted Latin, visual-order Devanagari), running-header detection, paragraph rebuild and
sentence splitting are reused so the sentences seen here are the sentences the pack chunks were made from.
"""
from __future__ import annotations

import json
import math
import os
import re
import sqlite3
import unicodedata
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ncert"))
import ncert_build_pack as nb  # noqa: E402

ROOT = Path(os.environ.get("VANIGURU_MODELS", Path.home() / "vaniguru-models")) / "ncert"
PACK = ROOT / "ncert_pack.db"
TEXT = ROOT / "text"
EXEMPLAR_TEXT = ROOT / "exemplar_text"
WORK = ROOT / "build"            # intermediate jsonl (not shipped)
TOOLS = Path(__file__).resolve().parents[1]


# ---------------------------------------------------------------------------------------------
# Pack chapters
# ---------------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Chapter:
    code: str
    chapter: int
    grade: int
    subject: str
    book: str
    language: str
    title: str
    first_id: int
    last_id: int

    @property
    def key(self) -> str:
        return f"{self.code}{self.chapter:02d}"


def pack_chapters(pack: Path = PACK) -> list[Chapter]:
    db = sqlite3.connect(f"file:{pack}?mode=ro", uri=True)
    rows = db.execute(
        "SELECT code, chapter, grade, subject, book, language, chapter_title, min(id), max(id) "
        "FROM chunks GROUP BY code, chapter ORDER BY grade, subject, book, chapter").fetchall()
    db.close()
    return [Chapter(*r) for r in rows]


def chapter_chunks(db: sqlite3.Connection, ch: Chapter) -> list[tuple[int, str]]:
    return db.execute("SELECT id, text FROM chunks WHERE id BETWEEN ? AND ? ORDER BY id",
                      (ch.first_id, ch.last_id)).fetchall()


# ---------------------------------------------------------------------------------------------
# Raw lines (item extraction keeps short lines such as "1." that the pack cleaner drops)
# ---------------------------------------------------------------------------------------------

_FOOTER = re.compile(r"(?:^|\s)(?:Reprint|Rationali[sz]ed)\s*(?:19|20)\d\d\s*[-–]\s*\d{2,4}\b"
                     r"|(?:^|\s)(?:19|20)\d\d\s*[-–]\s*\d{2}(?=\s|$)|not to be republished|©\s*NCERT",
                     re.IGNORECASE)
LEGACY_HINDI = re.compile("[åìòÎ]")


@dataclass
class RawLine:
    page: int
    text: str


def load_raw(ch: Chapter) -> dict | None:
    f = TEXT / ch.code / f"{ch.code}{ch.chapter:02d}.json"
    if not f.exists():
        return None
    return json.loads(f.read_text(encoding="utf-8"))


def raw_lines(ch: Chapter, record: dict | None = None) -> list[RawLine]:
    record = record or load_raw(ch)
    if not record:
        return []
    pages = nb.prepare_pages(record["pages"], ch.language)
    running = nb.find_running_keys(pages)
    book_keys = nb._book_keys(ch.book, ch.subject)
    out: list[RawLine] = []
    for pi, page in enumerate(pages):
        edge = set(nb._edge_lines(page))
        texts = [l.text for l in page]
        i = 0
        while i < len(texts):
            # letter-per-line display headings: E / X / E / R / C / I / S / E / S
            j = i
            while j < len(texts) and len(texts[j]) == 1 and texts[j].isalpha():
                j += 1
            if j - i >= 4:
                out.append(RawLine(pi, "".join(texts[i:j])))
                i = j
                continue
            t = texts[i]
            key = nb.line_key(t)
            if i in edge and (key in running or nb._is_book_key(key, book_keys)):
                i += 1
                continue
            if nb._STAMP.search(t) or nb._SLUG.search(t) or re.fullmatch(r"\d{1,3}", t):
                i += 1
                continue
            t = _FOOTER.sub(" ", t).strip()
            if t:
                out.append(RawLine(pi, t))
            i += 1
    return out


def norm_ws(s: str) -> str:
    return re.sub(r"\s+", " ", s).strip()


def raw_haystack(ch: Chapter, record: dict | None = None) -> str:
    """The chapter's raw text, repaired and whitespace-normalised: the verifier's 'stem is printed' check."""
    return norm_ws(" ".join(l.text for l in raw_lines(ch, record)))


# ---------------------------------------------------------------------------------------------
# Sentences of the teaching text (support candidates)
# ---------------------------------------------------------------------------------------------

@dataclass
class Sentence:
    text: str
    page: int
    heading: str = ""


def prose_sentences(ch: Chapter, record: dict | None = None, skip_pages_lines: set[tuple[int, str]] | None = None
                    ) -> list[Sentence]:
    """Sentences of the chapter's prose, in order, each with its page and the nearest heading above it."""
    record = record or load_raw(ch)
    if not record:
        return []
    pages = nb.prepare_pages(record["pages"], ch.language)
    running = nb.find_running_keys(pages)
    lines = nb.clean_lines(pages, running, set(), ch.language)
    if skip_pages_lines:
        lines = [l for l in lines if (l.page, l.text) not in skip_pages_lines]
    out: list[Sentence] = []
    heading = ""
    # paragraphs keep a page: rebuild per run of lines so page numbers survive
    paras: list[tuple[str, int]] = []
    buf: list = []
    for line in lines:
        buf.append(line)
    for p in nb.lines_to_paragraphs(buf):
        paras.append((p, -1))
    # page lookup by first 40 chars of each line
    first_page: dict[str, int] = {}
    for l in lines:
        first_page.setdefault(l.text[:40], l.page)
    page = 0
    for p, _ in paras:
        page = first_page.get(p[:40], page)
        if nb.is_heading_like(p) and len(p.split()) <= 9:
            heading = re.sub(r"^\d{1,2}(?:\.\d{1,2})+\s*", "", p).strip()
            continue
        for s in nb.split_sentences(p):
            s = _FOOTER.sub(" ", s).strip()
            if len(s) >= 12:
                out.append(Sentence(norm_ws(s), page, heading))
    return out


# ---------------------------------------------------------------------------------------------
# Tokens, BM25
# ---------------------------------------------------------------------------------------------

STOP = set(nb.EN_STOP) | set(nb.HI_STOP) | set(
    """following give name state explain describe write what why how which define mention list brief briefly answer
    question questions short note notes example examples one two three four many much also using used use called known
    shown its it's does doing done make made get gets got very would say said tell told find given among between
    within without about over under after before during each every both either neither true false correct statement
    statements words word sentence sentences fill blanks blank choose option options different means mean meant""".split())


def stem_word(w: str) -> str:
    if not w.isascii():
        return w
    for suf in ("ically", "ations", "ation", "ness", "ments", "ment", "ings", "ing", "ies", "ied", "es", "ed", "ly", "s"):
        if len(w) > len(suf) + 3 and w.endswith(suf):
            w = w[: -len(suf)]
            if suf in ("ies", "ied"):
                w += "y"
            break
    return w


_TOK = re.compile(r"[a-z0-9]+(?:'[a-z]+)?|[ऀ-ॣ०-ॿ]+")


def tokens(s: str, keep_stop: bool = False) -> list[str]:
    s = unicodedata.normalize("NFC", s.lower().replace("’", "'"))
    out = []
    for t in _TOK.findall(s):
        t = t.replace("'s", "")
        if not keep_stop and (t in STOP or len(t) < 2):
            continue
        out.append(stem_word(t))
    return out


class BM25:
    def __init__(self, docs: list[list[str]], k1: float = 1.4, b: float = 0.75):
        self.docs = docs
        self.k1, self.b = k1, b
        self.n = len(docs)
        self.avg = sum(len(d) for d in docs) / max(1, self.n)
        df: Counter = Counter()
        for d in docs:
            df.update(set(d))
        self.idf = {t: math.log(1 + (self.n - c + 0.5) / (c + 0.5)) for t, c in df.items()}
        self.tf = [Counter(d) for d in docs]

    def score(self, q: list[str], i: int) -> float:
        tf, dl = self.tf[i], len(self.docs[i])
        s = 0.0
        for t in set(q):
            f = tf.get(t)
            if f:
                s += self.idf.get(t, 0) * f * (self.k1 + 1) / (f + self.k1 * (1 - self.b + self.b * dl / max(1, self.avg)))
        return s

    def top(self, q: list[str], k: int = 3) -> list[tuple[int, float]]:
        scored = [(i, self.score(q, i)) for i in range(self.n)]
        scored.sort(key=lambda x: -x[1])
        return [x for x in scored[:k] if x[1] > 0]


def coverage(needle: list[str], hay: list[str]) -> float:
    if not needle:
        return 0.0
    h = set(hay)
    return sum(t in h for t in needle) / len(needle)


# ---------------------------------------------------------------------------------------------
# Chunk lookup
# ---------------------------------------------------------------------------------------------

class ChunkIndex:
    """Find the pack chunk that holds a sentence (whitespace/case-normalised substring)."""

    def __init__(self, chunks: list[tuple[int, str]]):
        self.chunks = [(cid, norm_ws(t).lower()) for cid, t in chunks]

    def find(self, sentence: str) -> int | None:
        s = norm_ws(sentence).lower()
        for probe in (s, s[:120], s[:60]):
            if len(probe) < 25 and probe is not s:
                continue
            for cid, t in self.chunks:
                if probe in t:
                    return cid
        return None

    def find_span(self, sentence: str) -> tuple[int, int, int] | None:
        s = norm_ws(sentence)
        for cid, t in self.chunks:
            i = t.find(s.lower())
            if i >= 0:
                return cid, i, i + len(s)
        return None


# ---------------------------------------------------------------------------------------------
# Spoken forms
# ---------------------------------------------------------------------------------------------

_SPOKEN = [
    (re.compile(r"Ω"), " ohm"), (re.compile(r"°\s*C\b"), " degree Celsius"), (re.compile(r"°"), " degree"),
    (re.compile(r"\s*×\s*"), " times "), (re.compile(r"\s*÷\s*"), " divided by "),
    (re.compile(r"\s*=\s*"), " equals "), (re.compile(r"→"), " gives "), (re.compile(r"_{2,}|…{2,}|\.{4,}"), " blank "),
    (re.compile(r"%"), " percent"), (re.compile(r"&"), " and "), (re.compile(r"\bi\.e\.", re.I), "that is"),
    (re.compile(r"\be\.g\.", re.I), "for example"), (re.compile(r"\betc\.", re.I), "etcetera"),
]
MATH_UNSAFE = re.compile(r"[√∫∑∏∂∇π≤≥≠≈∞∈∩∪⊂]"
                         r"|\b(?:sin|cos|tan|cot|sec|cosec|log)\b|\b\w+\s*[–−-]\s*1\b(?=\s*\()|\^|\b[a-z]\s*\d\s*[+–−-]"
                         r"|\bd[xy]\b|\bdy\s*/\s*dx|\blim\b|\b10\s*[–−-]\s*\d|\b\d+\s*/\s*\d+\s*/")
_FORMULA_TOKEN = re.compile(r"\b(?=\w*\d)(?=\w*[A-Za-z])[A-Za-z]{1,3}\d[A-Za-z0-9]*\b")


def spoken(stem: str, subject: str) -> tuple[str, bool]:
    """(TTS-safe text, math_unsafe). Chemical formulae read letter by letter; other letter+digit tokens are unsafe."""
    unsafe = bool(MATH_UNSAFE.search(stem))
    s = stem
    for pat, rep in _SPOKEN:
        s = pat.sub(rep, s)

    def formula(m: re.Match) -> str:
        nonlocal unsafe
        tok = m.group(0)
        if subject in ("Chemistry", "Science", "Biology", "Biotechnology") and re.fullmatch(r"(?:[A-Z][a-z]?\d*)+", tok):
            return " ".join(re.findall(r"[A-Z][a-z]?|\d+", tok))
        if re.fullmatch(r"[A-Z]\d{1,4}", tok) or re.fullmatch(r"\d+[a-z]{1,3}", tok):  # "Q1", "5th", "2m"
            return tok
        unsafe = True
        return tok
    s = _FORMULA_TOKEN.sub(formula, s)
    s = s.replace("–", " minus ") if subject in ("Mathematics", "Physics", "Chemistry") and re.search(r"\d\s*–\s*\d", s) else s
    return norm_ws(s), unsafe


# ---------------------------------------------------------------------------------------------
# Hindi word list (from the clean Hindi chunks) for the doubled-syllable check
# ---------------------------------------------------------------------------------------------

_HINDI_VOCAB: Counter | None = None


def hindi_vocab() -> Counter:
    global _HINDI_VOCAB
    if _HINDI_VOCAB is None:
        db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
        c: Counter = Counter()
        for (t,) in db.execute("SELECT text FROM chunks WHERE language='hi'"):
            c.update(re.findall(r"[ऀ-ॣ॰-ॿ]+", t))
        db.close()
        _HINDI_VOCAB = c
    return _HINDI_VOCAB


_DUP_SYL = re.compile(r"([क-ह][ा-ौ]?)\1")


def fix_hindi_word(w: str) -> tuple[str, bool]:
    """Collapse a doubled syllable (स्थाथान -> स्थान) when the result is a known word. Returns (word, ok)."""
    vocab = hindi_vocab()
    if vocab[w] >= 3 or not _DUP_SYL.search(w):
        return w, True
    cur = w
    for _ in range(3):
        nxt = _DUP_SYL.sub(r"\1", cur, count=1)
        if nxt == cur:
            break
        cur = nxt
        if vocab[cur] >= 3:
            return cur, True
    # "थाथा" style: consonant + matra + same consonant + matra
    alt = re.sub(r"([क-ह])([ा-ौ])\1\2", r"\1\2", w)
    if alt != w and vocab[alt] >= 3:
        return alt, True
    return w, vocab[w] >= 1


def repair_hindi(text: str) -> tuple[str, bool]:
    ok_all = True
    def sub(m: re.Match) -> str:
        nonlocal ok_all
        w, ok = fix_hindi_word(m.group(0))
        ok_all &= ok
        return w
    return re.sub(r"[ऀ-ॣ॰-ॿ]+", sub, text), ok_all


def write_jsonl(path: Path, rows) -> int:
    path.parent.mkdir(parents=True, exist_ok=True)
    n = 0
    with open(path, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
            n += 1
    return n


def read_jsonl(path: Path) -> list[dict]:
    with open(path, encoding="utf-8") as f:
        return [json.loads(l) for l in f if l.strip()]
