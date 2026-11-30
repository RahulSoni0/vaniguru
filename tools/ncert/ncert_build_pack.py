#!/usr/bin/env python3
"""Clean, chunk and index the extracted NCERT text into the offline content pack.

Input   ~/vaniguru-models/ncert/text/<code>/<code><NN>.json   (written by ncert_ingest.py)
Output  ~/vaniguru-models/ncert/ncert_pack.db                 (docs/KRD.md §10.2 schema)

What happens to each chapter:
  1. repair    undo two PDF font artefacts (glyph-shifted Latin, visual-order Devanagari)
  2. clean     drop running headers/footers, page numbers, stamps, captions, labels and
               table debris; rebuild paragraphs; de-hyphenate line breaks
  3. title     chapter title from the running header, else from the first page
  4. reject    chapters that are not real language (too short, garbled, legacy Hindi fonts)
  5. chunk     ~700-1,000 character chunks on sentence boundaries, one-sentence overlap
  6. filter    skip chunks that are exercises, number tables or other non-prose

The pack is written to a temporary file and renamed, so a half-built pack is never left at
the final path. It is safe to run while ncert_ingest.py is still writing: only complete
*.json files are read (the ingester writes *.part and renames).

Output is deterministic: the same input files give a byte-identical pack. `built_at` is the
newest input file's modification time (or SOURCE_DATE_EPOCH when set), not the wall clock.

Usage:
  tools/.venv/bin/python tools/ncert/ncert_build_pack.py [--text-dir DIR] [--out FILE]
                                                         [--only CODE ...] [--quiet]
  tools/.venv/bin/python tools/ncert/ncert_build_pack.py --stats [--out FILE]
  tools/.venv/bin/python tools/ncert/ncert_build_pack.py --dump iesc1 11   # inspect one chapter
"""
from __future__ import annotations

import argparse
import dataclasses
import datetime
import difflib
import json
import os
import re
import sqlite3
import sys
import unicodedata
from collections import Counter
from pathlib import Path

SCHEMA_VERSION = "1"

ROOT = Path(os.environ.get("VANIGURU_MODELS", Path.home() / "vaniguru-models")) / "ncert"
TEXT_DIR = ROOT / "text"
PACK_PATH = ROOT / "ncert_pack.db"

# ---- chunking -----------------------------------------------------------------------------
CHUNK_MIN = 700          # a chunk closes at the first paragraph end past this size
CHUNK_MAX = 1000         # never exceeded, except by a merged tail (CHUNK_TAIL_MAX)
CHUNK_FLOOR = 350        # a chunk is not closed below this size just because a long sentence follows
SENTENCE_MAX = CHUNK_MAX - CHUNK_FLOOR   # longer "sentences" are table debris and get split
OVERLAP_MAX = 250        # a longer closing sentence is not repeated in the next chunk
TAIL_MIN = 300           # a shorter final chunk is merged into the previous one
CHUNK_TAIL_MAX = 1250
CHUNK_KEEP_MIN = 200     # chunks shorter than this are not worth indexing

# ---- rejection ----------------------------------------------------------------------------
MIN_CHAPTER_CHARS = 400

EDGE_LINES = 4           # running headers/footers are looked for in this many lines at each page edge


# =============================================================================================
# Characters
# =============================================================================================

DEVANAGARI = "\u0900-\u097f"
_DEV_LETTER = re.compile(r"[\u0904-\u0939\u0958-\u0961\u0972-\u097f]")
_LATIN_LETTER = re.compile(r"[A-Za-z\u00c0-\u024f\u1e00-\u1eff]")


def _build_translation() -> dict[int, str | None]:
    table: dict[int, str | None] = {}
    for ch in "\t\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u202f\u205f\u3000":
        table[ord(ch)] = " "
    # Invisible characters. ZWJ/ZWNJ only change how a Devanagari conjunct is drawn, and they
    # split a word into two FTS tokens, so they go too.
    for ch in "\u00ad\u200b\u200c\u200d\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2060\ufeff":
        table[ord(ch)] = None
    for ligature, plain in {"\ufb00": "ff", "\ufb01": "fi", "\ufb02": "fl", "\ufb03": "ffi",
                            "\ufb04": "ffl", "\ufb05": "st", "\ufb06": "st"}.items():
        table[ord(ligature)] = plain
    # Symbol-font text extracted into the private-use area: U+F020..U+F07E is plain ASCII.
    for code in range(0x20, 0x7F):
        table[0xF000 + code] = chr(code)
    # C0/C1 controls (bullets and list tabs in these PDFs) become spaces.
    for code in list(range(0x00, 0x20)) + list(range(0x7F, 0xA0)):
        table[code] = " "
    return table


_TRANSLATION = _build_translation()
_BULLET_START = re.compile(r"^[\u2022\u2023\u25e6\u2043\u2219\u25cf\u25cb\u25aa\u25a0\u25a1\u25c6\u25c7"
                           r"\u25ba\u25b6\u27a2\u27a4\u2713\u2714\u2605\u2606\u2756\u020e\u00c6\u00d8\u2666\u2794\u261e]+\s*")
_SPACED_LETTERS = re.compile(r"(?<![^\W\d_])(?:[^\W\d_] ){4,}[^\W\d_](?![^\W\d_])")
_DOUBLED_SIGN = re.compile(r"([\u0901-\u0903\u093c\u093e-\u094d])\1+")
_BLANK_RUN = re.compile(r"(?:[._\u2025\u2026]\s?){4,}|_{2,}")
_URL = re.compile(r"(?:https?://|www\.)\S+", re.IGNORECASE)
_SPACES = re.compile(r" {2,}")
BLANK = "____"           # placeholder for a fill-in line; counted by the exercise filter, removed from chunks


def normalize_text(raw: str) -> str:
    """One extracted line -> clean text: no control or invisible characters, single spaces."""
    text = unicodedata.normalize("NFC", raw.translate(_TRANSLATION))
    text = _URL.sub(" ", text)
    text = _BLANK_RUN.sub(f" {BLANK} ", text)
    text = _DOUBLED_SIGN.sub(r"\1", text)
    text = _SPACES.sub(" ", text).strip()
    text = _BULLET_START.sub("", text)
    # "E X E R C I S E S", "H I M A L A Y A S": letter-spaced display type.
    text = _SPACED_LETTERS.sub(lambda m: m.group(0).replace(" ", ""), text)
    return text


# ---- glyph-shifted Latin ---------------------------------------------------------------------
# Some PDFs embed a font without a Unicode map; PyMuPDF then returns glyph ids, which for these
# fonts are the character code minus 29: "the big" comes out as "WKH\x03ELJ". Words written in a
# normally mapped font can sit on the same line, so the decision is made per token.

_SHIFT = 29
_SHIFT_LIGATURES = {"\u0835": "ff", "\u0838": "fi", "\u0839": "fl"}
_SHIFT_PROOF = frozenset(chr(c) for c in (*range(0x03, 0x07), *range(0x0B, 0x20)))  # not \t \a \b \n
_VOWELS = frozenset("AEIOUaeiou")


def _shiftable(token: str) -> bool:
    return all(0x03 <= ord(ch) <= 0x5D or ch in _SHIFT_LIGATURES for ch in token)


def _unshift(token: str) -> str:
    return "".join(_SHIFT_LIGATURES.get(ch) or chr(ord(ch) + _SHIFT) for ch in token)


def _vowel_share(letters: str) -> float:
    return sum(ch in _VOWELS for ch in letters) / len(letters) if letters else 0.0


def unshift_line(raw: str, previous_shifted: bool = False) -> tuple[str, bool]:
    """Decode glyph-shifted tokens of one raw line. Returns (line, whether anything was decoded)."""
    if not raw or raw.islower():
        return raw, False
    tokens = raw.split(" ")
    proven: list[int] = []
    candidates: list[int] = []
    for index, token in enumerate(tokens):
        if not token or not _shiftable(token):
            continue
        if any(ch in _SHIFT_PROOF for ch in token):
            proven.append(index)
        elif any("D" <= ch <= "]" for ch in token):
            candidates.append(index)
    decode = set(proven)
    if candidates:
        letters = "".join(ch for i in candidates for ch in tokens[i] if "A" <= ch <= "Z")
        # Shifted lower-case never produces A, B or C, and e/t/a/o land on consonants.
        plausible = not any(ch in "ABC" for ch in letters)
        decoded_letters = "".join(ch for i in candidates for ch in _unshift(tokens[i]) if ch.isalpha())
        if proven and plausible:
            decode.update(candidates)
        elif plausible and decoded_letters:
            decoded_ok = 0.2 <= _vowel_share(decoded_letters) <= 0.65
            strong = len(letters) >= 8 and len(candidates) >= 2 and _vowel_share(letters) <= 0.2
            if decoded_ok and (strong or (previous_shifted and _vowel_share(letters) <= 0.34)):
                decode.update(candidates)
    if not decode:
        return raw, False
    return " ".join(_unshift(t) if i in decode else t for i, t in enumerate(tokens)), True


# ---- visual-order Devanagari -----------------------------------------------------------------
# One family of NCERT Hindi PDFs stores Devanagari in the order it is drawn: the short-i sign
# before its consonant, the reph after its syllable, conjuncts split by a space, and a handful
# of ligature glyphs mapped to Latin letters. The text is real Hindi and worth repairing.

_C = r"[\u0915-\u0939\u0958-\u095f]"
_CLUSTER = rf"(?:{_C}\u093c?\u094d)*{_C}\u093c?"
_SIGNS = r"[\u0901-\u0903\u093e-\u094c]*"
_PRE_BASE_I = re.compile(rf"(?<!{_C})(?<!\u093c)\u093f")
_REPH_AFTER = re.compile(rf"({_CLUSTER})({_SIGNS})\u0930\u094d")
_I_BEFORE = re.compile(rf"\u093f({_CLUSTER})")
_SPLIT_CONJUNCT = re.compile(rf"(\S*{_C}\u094d) (?={_C})")
_GLYPHS = {
    "\u00ec": "\u0940",              # ì  -> ī sign
    "\u00f2": "\u0941",              # ò  -> u sign
    "\u00f3": "\u0942",              # ó  -> ū sign
    "\u00e5": "\u093f",              # å  -> i sign (drawn before the consonant)
    "\u0130": "\u093f",              # İ
    "\u012f": "\u093f",              # į
    "\u00b0": "\u0924\u094d\u0924",  # °  -> tta
    "\u00ea": "\u0940\u0930\u094d",  # ê  -> ī sign + reph
    "\u014e": "\u094b\u0902\u0930\u094d",  # Ŏ -> o sign + anusvara + reph
    "\u014d": "\u094b\u0930\u094d",  # ō  -> o sign + reph
    "\u00e0": "\u0915\u094d\u0937\u094d",  # à -> kṣ (half)
    "\u0185": "\u0915\u094d\u0924",  # ƅ  -> kta
    "\u01fd": "\u0924\u094d\u0915",  # ǽ  -> tka
}
_GLYPH_IN_WORD = re.compile(
    "(?<=[%s])[%s]|[%s](?=[%s])" % (DEVANAGARI, "".join(_GLYPHS), "".join(_GLYPHS), DEVANAGARI))
# Words that really end in a halant: the space after them is a word break, not a split conjunct.
_HALANT_FINAL = frozenset(
    "पश्चात् अर्थात् सन् महान् विद्वान् भगवान् श्रीमान् बुद्धिमान् वरन् किंचित् कदाचित् साक्षात् सम्राट् "
    "परिषद् संसद् स्वयम् अकस्मात् जगत् पृथक् सम्यक् वाक् सत् चित् विराट् हठात् तत् एवम् अहम् त्वम् "
    "शरत् विद्युत् महत् बृहत् यावत् तावत् ईषत् दिक् ऋत्विक् प्राक् भिषक्".split())


def is_visual_order_devanagari(text: str) -> bool:
    total = text.count("\u093f")
    return total >= 20 and len(_PRE_BASE_I.findall(text)) / total >= 0.3


def _join_conjunct(match: re.Match) -> str:
    word = match.group(1)
    if word.lstrip("\"'([\u2018\u201c") in _HALANT_FINAL:
        return match.group(0)
    return word


def repair_visual_devanagari(text: str) -> str:
    """Reorder visual-order Devanagari into logical (Unicode) order."""
    text = text.replace("\u0907\u00ab", "\u0908\u0902")            # इ« -> ईं
    text = re.sub("(?<=[%s])\u00ab" % DEVANAGARI, "\u0930\u094d\u0902", text)  # « -> reph + anusvara
    text = _GLYPH_IN_WORD.sub(lambda m: _GLYPHS[m.group(0)], text)
    text = _REPH_AFTER.sub("\u0930\u094d\\1\\2", text)
    text = _SPLIT_CONJUNCT.sub(_join_conjunct, text)
    text = _I_BEFORE.sub("\\1\u093f", text)
    return unicodedata.normalize("NFC", text)


# ---- what kind of characters is this? -----------------------------------------------------------

def _is_bad_char(ch: str) -> bool:
    """Characters that only appear when a font had no usable Unicode map."""
    code = ord(ch)
    if code < 0x20 or 0x7F <= code < 0xA0:
        return ch not in "\t\n\r"
    if 0xE000 <= code <= 0xF8FF or code >= 0xF0000 or code == 0xFFFD:
        return True
    if 0x0590 <= code <= 0x08FF:      # right-to-left blocks: glyph ids, never real text in these books
        return True
    return unicodedata.category(ch) == "Cn"


def bad_char_share(text: str) -> float:
    visible = [ch for ch in text if not ch.isspace() or _is_bad_char(ch)]
    return sum(_is_bad_char(ch) for ch in visible) / len(visible) if visible else 0.0


def script_counts(text: str) -> tuple[int, int]:
    """(Devanagari letters, Latin letters)."""
    return len(_DEV_LETTER.findall(text)), len(_LATIN_LETTER.findall(text))


_WORD = re.compile(r"[A-Za-z\u00c0-\u024f\u1e00-\u1eff]+(?:['\u2019][a-z]+)?|[\u0900-\u0963\u0970-\u097f]+")

EN_STOP = frozenset("""
a an the of and or to in on at for from by with as is are was were be been being it its this that
these those which who whom whose what when where why how not no can could will would shall should
may might must has have had do does did we you they he she i our your their his her them us if
then than so such also into about but there here all some any each more most other only very
""".split())
HI_STOP = frozenset("""
है हैं था थे थी थीं हो होता होती होते हुआ हुई हुए का की के को में से पर और या तो भी ही कि जो यह वह
ये वे इस उस इन उन एक नहीं न कर करना करते करता करती किया लिए साथ तक जब तब अपने अपनी अपना क्या
कौन कैसे क्यों कुछ बहुत जा रहा रही रहे गया गई गए ने वाले वाली हम तुम आप मैं उसे इसे उन्हें
""".split())


def stop_word_share(text: str) -> float:
    """Share of words that are function words of the text's dominant script.

    Real prose sits around 0.35-0.5 in English and 0.25-0.4 in Hindi; labels, index fragments,
    tables and mis-decoded fonts sit near zero.
    """
    words = _WORD.findall(text)
    if not words:
        return 0.0
    devanagari, latin = script_counts(text)
    if devanagari > latin:
        return sum(w in HI_STOP for w in words) / len(words)
    return sum(w.lower() in EN_STOP for w in words) / len(words)


# =============================================================================================
# Lines
# =============================================================================================

@dataclasses.dataclass(frozen=True)
class Line:
    text: str
    soft: bool    # the raw line ended in whitespace: the typesetter wrapped here mid-paragraph
    page: int


def prepare_pages(pages: list[str], language: str) -> list[list[Line]]:
    """Raw page strings -> normalised, non-empty lines per page (artefact repairs applied)."""
    prepared: list[list[Line]] = []
    for number, page in enumerate(pages):
        lines: list[Line] = []
        shifted = False
        for raw in str(page).split("\n"):
            decoded, shifted_now = unshift_line(raw, shifted)
            text = normalize_text(decoded)
            if not text:
                continue
            shifted = shifted_now
            lines.append(Line(text, raw[-1:] in (" ", "\t", "\u00a0", "\x03"), number))
        prepared.append(lines)
    if language == "hi":
        everything = "\n".join(line.text for page in prepared for line in page)
        if is_visual_order_devanagari(everything):
            prepared = [[dataclasses.replace(line, text=repair_visual_devanagari(line.text)) for line in page]
                        for page in prepared]
    return prepared


def line_key(text: str) -> str:
    """Comparison key: case-folded, digits, punctuation and symbols removed."""
    out = []
    for ch in text.casefold():
        out.append(" " if unicodedata.category(ch)[0] in "PSNZC" else ch)
    return " ".join("".join(out).split())


_STAMP = re.compile(
    r"^(?:(?:reprint|rationali[sz]ed)\s*)?(?:19|20)\d\d\s*[-\u2013\u2014]\s*(?:\d\d|\d{4})$"
    r"|not to be republished|^\u00a9\s*ncert|^ncert$", re.IGNORECASE)
_PAGE_NUMBER = re.compile(r"^[\[(]?\d{1,4}[\])]?$")
_ROMAN = re.compile(r"^(?=[ivxlc])c{0,3}(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})$", re.IGNORECASE)
_MARKER = re.compile(
    r"^(?:chapter|unit|lesson|theme|module|part|\u0905\u0927\u094d\u092f\u093e\u092f|\u092a\u093e\u0920|\u0907\u0915\u093e\u0908)"
    r"\s*[-\u2013\u2014:.]?\s*(\d{1,2}|[ivx]{1,4})?$", re.IGNORECASE)
_BOOK_HEADER = re.compile(
    r"^(?=.{0,90}$)(?:.*\btextbook\s+(?:of|for|in)\b.*"
    r"|.*[|\u2014\u2013\u2015-]\s*(?:\S+\s+){0,5}?grade\s*\d{1,2}\b.*)$", re.IGNORECASE)
_SLUG = re.compile(r"\.indd\b|\b\d{1,2}/\d{1,2}/\d{4}\s+\d{1,2}:\d{2}|\b\d{1,2}-\d{1,2}-\d{4}\s+\d{1,2}:\d{2}", re.IGNORECASE)
_JUNK_INSIDE = re.compile(r"[\\^\]\[{}|~`@#$]")
_HAS_ALNUM = re.compile(r"[^\W_]")
_HAS_LETTER = re.compile(r"[^\W\d_]")
_ICON_LABELS = {("math", "talk"), ("try", "this"), ("more to", "know!"), ("the big", "questions")}


def _is_garbled_line(text: str) -> bool:
    if bad_char_share(text) >= 0.2:
        return True
    tokens = [t for t in text.split(" ") if _HAS_LETTER.search(t)]
    if len(text) < 6 or not tokens:
        return False
    junk = sum(1 for t in tokens if _JUNK_INSIDE.search(t.strip("[](){}|")))
    return junk / len(tokens) >= 0.4


def is_noise_line(text: str) -> bool:
    """Lines that are never content, wherever they sit on the page."""
    if len(text) <= 1 or not _HAS_LETTER.search(text.replace(BLANK, "")):
        return True     # single characters, bare numbers, numeric table cells, rules and leaders
    if _STAMP.search(text) or _PAGE_NUMBER.match(text) or _ROMAN.match(text) or _MARKER.match(text):
        return True
    if _BOOK_HEADER.match(text) or _SLUG.search(text):
        return True     # "Curiosity | Textbook of Science | Grade 6", "Chapter 11.indd 168 4/3/2025 4:56:40 PM"
    return _is_garbled_line(text)


_CAPTION = re.compile(
    r"^(?:fig(?:ure)?s?\.?|table|map|plate|\u091a\u093f\u0924\u094d\u0930|\u0924\u093e\u0932\u093f\u0915\u093e|\u0906\u0915\u0943\u0924\u093f)"
    r"\s*\d+(?:\.\d+)*\s*(?:\([a-z]\))?\s*[:.\u2014\u2013-]?\s*(.*)$", re.IGNORECASE)
_CAPTION_PROSE = re.compile(
    r"^(?:shows?|is|are|was|gives?|depicts?|illustrates?|represents?|and|to|in|we|you|has|have|can|also|below|above)\b",
    re.IGNORECASE)
_TERMINAL = ".?!\u0964\u0965"
_CLOSERS = "\"'\u201d\u2019)]"
_LIST_START = re.compile(
    r"^(?:\(?\d{1,2}[.)]|\(?[a-zA-Z][.)]|\((?:[ivx]{1,4}|[a-z])\)|Q\.?\s?\d|[\u2022\u2013\u2014-]\s"
    r"|\(?[\u0915-\u0939][.)]\s)")
_FUNCTION_END = frozenset("a an the of and or to in on at for from by with as is are was were be that which "
                          "this these those their its our your his her into than but if when while".split())


def ends_sentence(text: str) -> bool:
    return text.rstrip(_CLOSERS)[-1:] in _TERMINAL if text else False


def _starts_lower(text: str) -> bool:
    for ch in text:
        if ch.isalpha():
            return ch.islower()
        if ch.isdigit():
            return False
    return False


def _is_label(text: str, max_words: int) -> bool:
    return (len(text) <= 24 and len(text.split()) <= max_words and not ends_sentence(text)
            and text[-1] not in ",;")


def is_heading_like(text: str, following: str | None = None) -> bool:
    """A short display line (title, section heading), not the first line of a wrapped sentence."""
    if not 3 <= len(text) <= 64:
        return False
    words = text.split()
    if len(words) > 10 or text[-1] in ".,;:\u0964\u0965" or BLANK in text:
        return False
    first = next((ch for ch in text if ch.isalnum()), "")
    if not first or first.islower():
        return False
    if words[-1].casefold() in _FUNCTION_END or re.search(r"\w{4,}\.\s+\S", text):
        return False
    letters = sum(ch.isalpha() or unicodedata.category(ch)[0] == "M" for ch in text)
    if letters / len(text.replace(" ", "")) < 0.7:
        return False
    return following is None or not _starts_lower(following)


def _is_title_cased(text: str) -> bool:
    words = [w for w in re.findall(r"[^\W\d_]+", text) if len(w) > 3]
    if not words:
        return text[:1].isupper() or bool(re.match(r"\d+\.\d+", text))
    return sum(w[0].isupper() for w in words) / len(words) >= 0.6


# =============================================================================================
# Running headers and the chapter title
# =============================================================================================

# Hindi readers print their own name in Devanagari in the running header; the catalogue has it in Latin.
_HINDI_BOOK_NAMES = {
    "malhar": "मल्हार", "vasant": "वसंत", "durva": "दूर्वा", "bharat ki khoj": "भारत की खोज",
    "sanshipt budhcharit": "संक्षिप्त बुद्धचरित", "ganga": "गंगा", "kritika": "कृतिका", "kshitij": "क्षितिज",
    "sparsh": "स्पर्श", "sanchayan": "संचयन", "antral": "अंतराल", "aroh": "आरोह", "antra": "अंतरा",
    "vitan": "वितान",
}
_PART_SUFFIX = re.compile(r"\s*(?:[-\u2013]\s*|\b)(?:part|bhag|\u092d\u093e\u0917)?[\s-]*(?:\d|i{1,3}|iv)$", re.IGNORECASE)
_TITLE_NUMBER = re.compile(r"^(?:(?:chapter|unit)\s*)?(\d{1,2})\s*[–—―:.•-]\s*(?=\S)", re.IGNORECASE)
_PAGE_DECORATION = re.compile(r"^\d{1,3}\s*[|/]\s*(?=\S)|(?<=\S)\s*[|/]\s*\d{1,3}$")
_NOT_A_TITLE = re.compile(r"^(?:activity|exercises?|example|box|notes? for the teacher|let us|answers?)\b", re.IGNORECASE)
_BOOK_SUFFIX = frozenset("i ii iii iv v vi xi xii part bhag class grade textbook".split())
_ROMAN_WORD = re.compile(r"^(?:ii|iii|iv|vi|vii|viii|ix|xi|xii)$")
_SMALL_WORDS = frozenset("a an and as at but by for from in into nor of on or the to with vs via".split())
_REPEATS = re.compile(r"(.)\1+")


def _edge_lines(page: list[Line]) -> list[int]:
    count = len(page)
    return sorted(set(range(min(EDGE_LINES, count))) | set(range(max(0, count - EDGE_LINES), count)))


def find_running_keys(pages: list[list[Line]]) -> dict[str, int]:
    """Keys of lines repeated at the top or bottom of many pages -> number of pages."""
    seen: Counter[str] = Counter()
    for page in pages:
        keys = {line_key(page[i].text) for i in _edge_lines(page)}
        seen.update(k for k in keys if k and len(k) <= 80)
    total = len(pages)
    needed = max(2 if total <= 7 else 3, -(-total // 5))    # at least a fifth of the pages
    return {key: count for key, count in seen.items() if count >= needed}


def _book_keys(book: str, subject: str) -> set[str]:
    keys = {line_key(book), line_key(subject), line_key(_PART_SUFFIX.sub("", book))}
    for latin, devanagari in _HINDI_BOOK_NAMES.items():
        if line_key(book).startswith(latin):
            keys.add(line_key(devanagari))
    keys.discard("")
    # Compared with repeated characters collapsed: these PDFs sometimes double a glyph.
    return {_REPEATS.sub(r"\1", key) for key in keys}


def _is_book_key(key: str, book_keys: set[str]) -> bool:
    """Is this header the book's own name? Tolerant of "– Part II" suffixes, split letters
    ("De moc ra tic Polit ics") and the spelling slips in the catalogue ("Pratical Work ...")."""
    if _REPEATS.sub(r"\1", key) in book_keys:
        return True
    words = key.split()
    while words and words[-1] in _BOOK_SUFFIX:
        words.pop()
    core = _REPEATS.sub(r"\1", "".join(words))
    if not core:
        return False
    for book_key in book_keys:
        squeezed = book_key.replace(" ", "")
        if core == squeezed:
            return True
        if len(squeezed) >= 8 and difflib.SequenceMatcher(None, core, squeezed).ratio() >= 0.88:
            return True
    return False


def clean_title(text: str) -> str:
    title = _PAGE_DECORATION.sub("", text.strip())
    title = _TITLE_NUMBER.sub("", title)
    title = re.sub(r"\s+", " ", title).strip(" \t:;,.|/•–—―-")
    repeated = re.match(r"^(.{3,}?)(?: \1)+$", title)      # shadowed display type extracts two or three times
    if repeated:
        title = repeated.group(1)
    letters = [ch for ch in title if ch.isascii() and ch.isalpha()]
    if letters and (all(ch.isupper() for ch in letters) or all(ch.islower() for ch in letters)):
        words = title.lower().split(" ")
        title = " ".join(w.upper() if _ROMAN_WORD.match(w) else w if (i and w in _SMALL_WORDS)
                         else w[:1].upper() + w[1:] for i, w in enumerate(words))
        title = re.sub(r"([:—–-] ?)([a-z])", lambda m: m.group(1) + m.group(2).upper(), title)
    return title


def _valid_title(title: str, language: str) -> bool:
    if not 3 <= len(title) <= 90 or bad_char_share(title) > 0 or _is_garbled_line(title):
        return False
    devanagari, latin = script_counts(title)
    if devanagari + latin < 2:
        return False
    if language == "en" and latin < devanagari:
        return False
    if _CAPTION.match(title) or _NOT_A_TITLE.match(title) or re.search(r"\w{4,}\.\s+\S", title):
        return False        # a figure caption, a box heading, or a sentence rather than a title
    stray = [w for w in title.split() if len(w) == 1 and w.isalpha() and w.isascii() and w not in "aAI"]
    if len(stray) >= 2:
        return False        # "Po we r -sha r ing": display type extracted in pieces
    return not (_STAMP.search(title) or _MARKER.match(title) or _BOOK_HEADER.match(title) or _SLUG.search(title))


def _header_text(variants: Counter[str]) -> str:
    """The text of a running header, without the page number printed beside it."""
    stripped: Counter[str] = Counter()
    trailing = {m.group(0) for v in variants if (m := re.search(r"\s+\d{1,3}$", v))}
    leading = {m.group(0) for v in variants if (m := re.match(r"\d{1,3}\s+(?=[^\W\d])", v))}
    for variant, count in variants.items():
        text = _PAGE_DECORATION.sub("", variant)
        if len(trailing) >= 2:
            text = re.sub(r"\s+\d{1,3}$", "", text)       # "COAL AND PETROLEUM 39", "... 41"
        if len(leading) >= 2:
            text = re.sub(r"^\d{1,3}\s+(?=[^\W\d])", "", text)   # "16 MATHEMATICS"
        stripped[text.strip()] += count
    # Most common; on a tie prefer the one that looks like a heading, then a stable order.
    return max(stripped.items(), key=lambda item: (item[1], not _starts_lower(item[0]),
                                                   not ends_sentence(item[0]), item[0]))[0]


def _title_from_running(pages: list[list[Line]], running: dict[str, int], chapter: int,
                        book_keys: set[str], language: str) -> tuple[str, set[str]]:
    """(title, keys that make it up) from the running header, or ("", set())."""
    if not running:
        return "", set()
    first_page_key = line_key(" ".join(line.text for line in pages[0])) if pages else ""
    variants: dict[str, Counter[str]] = {}
    order: dict[str, int] = {}
    for page in pages:
        for i in _edge_lines(page):
            key = line_key(page[i].text)
            if key in running:
                variants.setdefault(key, Counter())[page[i].text] += 1
                order.setdefault(key, len(order))
    shown = {key: _header_text(texts) for key, texts in variants.items()}

    def usable(key: str) -> bool:
        text = shown[key]
        return not (_is_book_key(key, book_keys) or len(key) < 2 or is_noise_line(text)
                    or not _valid_title(clean_title(text), language))

    candidates: list[tuple[float, int, str]] = []
    for key, count in running.items():
        if not usable(key):
            continue
        score = float(count)
        if key in first_page_key:
            score += len(pages) * 0.5
        numbered = _TITLE_NUMBER.match(shown[key])
        if numbered and int(numbered.group(1)) == chapter:
            score += len(pages) * 0.5
        candidates.append((score, -order[key], key))
    if not candidates:
        return "", set()
    best = max(candidates)[2]
    keys = {best}
    title = shown[best]

    # A long title wraps onto a second and third header line: the lines always travel together.
    def neighbour(anchor: str, step: int) -> str | None:
        beside: Counter[str] = Counter()
        pages_with = 0
        for page in pages:
            for i in _edge_lines(page):
                if line_key(page[i].text) != anchor:
                    continue
                pages_with += 1
                if 0 <= i + step < len(page):
                    beside[line_key(page[i + step].text)] += 1
                break
        if not beside:
            return None
        other, together = max(beside.items(), key=lambda item: (item[1], item[0]))
        if other in chain or other not in running or not other or together < 0.8 * pages_with:
            return None
        if _is_book_key(other, book_keys) or is_noise_line(shown[other]):
            return None
        if abs(running[other] - running[anchor]) > max(1, running[anchor] // 5):
            return None
        later = other if step > 0 else anchor
        raw_later = max(variants[later].items(), key=lambda item: (item[1], item[0]))[0]
        if _TITLE_NUMBER.match(raw_later) or _PAGE_DECORATION.search(raw_later):
            return None     # a header in its own right (the theme line above "8 – Title"), not a continuation
        return other

    chain = [best]
    for step in (+1, -1):
        while len(chain) < 3:
            anchor = chain[-1] if step > 0 else chain[0]
            other = neighbour(anchor, step)
            if other is None:
                break
            joined = chain + [other] if step > 0 else [other] + chain
            on_first = " ".join(joined) in first_page_key
            if not on_first and any(key in first_page_key for key in joined):
                break
            chain = joined
    title = clean_title(" ".join(shown[key] for key in chain))
    if pages:
        title = _unfragment(title, pages[0])
    return (title, set(chain)) if _valid_title(title, language) else ("", set())


def _unfragment(title: str, first_page: list[Line]) -> str:
    """Prefer the opener's own spelling when the header was extracted in pieces ("Po we r -sha r ing")."""
    target = line_key(title).replace(" ", "")
    for size in (1, 2, 3):
        for i in range(len(first_page) - size + 1):
            text = " ".join(line.text for line in first_page[i:i + size])
            if text.count(" ") < title.count(" ") and line_key(text).replace(" ", "") == target:
                return clean_title(text)
    return title


def _title_from_decorated(pages: list[list[Line]], book_keys: set[str], language: str) -> str:
    """Arts books print "141 | PERSONALITIES" beside the page number, sometimes on one page only."""
    found: Counter[str] = Counter()
    for page in pages:
        for i in _edge_lines(page):
            text = page[i].text
            if _PAGE_DECORATION.search(text) and not _is_book_key(line_key(text), book_keys):
                found[clean_title(text)] += 1
    for title, _ in sorted(found.items(), key=lambda item: (-item[1], item[0])):
        if _valid_title(title, language) and not is_noise_line(title):
            return title
    return ""


def _heading_run(lines: list[Line], start: int, step: int) -> list[str]:
    """Up to three consecutive display lines from `start`, walking `step` (+1 down, -1 up).

    A display title is set in short lines ("Planning" / "for Kaushal" / "Mela"); a line that
    merely starts a wrapped sentence is long and is followed by a lower-case continuation.
    """
    def numbered(text: str) -> bool:
        return bool(re.match(r"^\d+\.\d+\s", text) or _LIST_START.match(text))

    run: list[int] = []
    i = start
    while 0 <= i < len(lines) and len(run) < 3:
        text = lines[i].text
        if numbered(text) or BLANK in text:
            break
        if step > 0 and run:
            continuation = len(text) <= 30 and text[-1] not in ".,;:।॥" and len(lines[run[-1]].text) <= 30
            if not (is_heading_like(text) or (continuation and _starts_lower(text))):
                break
        elif step < 0 and run:
            # Walking up: the line above continues into the one already taken.
            below = lines[run[-1]].text
            fits = len(text) <= 30 and len(below) <= 30 if _starts_lower(below) else True
            if not (is_heading_like(text) and fits):
                break
        elif not is_heading_like(text) and not (step < 0 and len(text) <= 30 and _starts_lower(text)
                                                and text[-1] not in ".,;:।॥"):
            break
        run.append(i)
        if sum(len(lines[j].text) for j in run) > 90:
            run.pop()
            break
        i += step
    ordered = sorted(run)
    if not ordered:
        return []
    if _starts_lower(lines[ordered[0]].text):
        return []
    after = ordered[-1] + 1
    if after < len(lines) and _starts_lower(lines[after].text) and len(lines[after].text) > 30:
        return []           # the "title" was the first line of a paragraph
    return [lines[j].text for j in ordered]


def _title_from_first_page(page: list[Line], chapter: int, book_keys: set[str], language: str) -> str:
    """Title from the chapter opener, which PyMuPDF emits either first or last on the page."""
    if not page:
        return ""
    numbers = {str(chapter), f"{chapter:02d}"}

    def is_number(text: str) -> bool:
        return text.strip("[]().") in numbers

    def skip(text: str) -> bool:
        return (bool(_STAMP.search(text)) or bool(_BOOK_HEADER.match(text)) or bool(_SLUG.search(text))
                or _is_book_key(line_key(text), book_keys)
                or (_PAGE_NUMBER.match(text) is not None and not is_number(text)))

    lines = [line for line in page if not skip(line.text)]
    attempts: list[list[str]] = []
    marked = False
    for i, line in enumerate(lines):
        if not _MARKER.match(line.text):
            continue
        marked = True
        below = i + 1
        if below < len(lines) and is_number(lines[below].text):
            below += 1
        above = i - 1
        if above >= 0 and is_number(lines[above].text):
            above -= 1
        attempts.append(_heading_run(lines, below, +1))
        attempts.append(_heading_run(lines, above, -1))
        break

    top = 0
    while top < len(lines) and (is_number(lines[top].text) or _MARKER.match(lines[top].text)):
        top += 1
    bottom = len(lines) - 1
    numbered_bottom = False
    while bottom >= 0 and (is_number(lines[bottom].text) or _MARKER.match(lines[bottom].text)):
        numbered_bottom = True
        bottom -= 1
    top_run = _heading_run(lines, top, +1)
    # Text at the foot of the page is a title only with a chapter number or marker to vouch for it;
    # otherwise it is a caption or the last line of the page.
    bottom_run = _heading_run(lines, bottom, -1) if (numbered_bottom or marked) else []
    attempts += [bottom_run, top_run] if numbered_bottom else [top_run, bottom_run]

    for run in attempts:
        if not run:
            continue
        title = clean_title(" ".join(run))
        if _valid_title(title, language) and not is_noise_line(title) and not _is_book_key(line_key(title), book_keys):
            return title
    return ""


def detect_title(pages: list[list[Line]], chapter: int, book: str, subject: str, language: str,
                 running: dict[str, int] | None = None) -> tuple[str, set[str]]:
    """(chapter title, line keys of the title) — falls back to "Chapter <n>"."""
    if running is None:
        running = find_running_keys(pages)
    book_keys = _book_keys(book, subject)
    title, keys = _title_from_running(pages, running, chapter, book_keys, language)
    if not title:
        title = _title_from_decorated(pages, book_keys, language)
        if not title and pages:
            title = _title_from_first_page(pages[0], chapter, book_keys, language)
        keys = {line_key(title)} if title else set()
    return (title or f"Chapter {chapter}"), keys


# =============================================================================================
# Cleaning: pages -> paragraphs
# =============================================================================================

_LATIN_WORD = re.compile(r"[A-Za-z]+")


def _vocabulary(pages: list[list[Line]]) -> Counter[str]:
    vocabulary: Counter[str] = Counter()
    for page in pages:
        for line in page:
            vocabulary.update(w.lower() for w in _LATIN_WORD.findall(line.text))
    return vocabulary


def _drop_labels_and_captions(lines: list[Line], language: str, soft_wrapped: bool) -> list[Line]:
    kept: list[Line] = []
    max_words = 2 if language == "hi" else 3
    i = 0
    while i < len(lines):
        line = lines[i]
        caption = _CAPTION.match(line.text)
        if caption and not _CAPTION_PROSE.match(caption.group(1)):
            # The caption runs on until its typeset line ends (or, without that hint, while the
            # next line reads as a continuation).
            j = i
            while j + 1 < len(lines) and j - i < 3:
                current, following = lines[j], lines[j + 1]
                if soft_wrapped:
                    if not current.soft:
                        break
                elif ends_sentence(current.text) or not _starts_lower(following.text):
                    break
                j += 1
            i = j + 1
            continue
        # Map labels, diagram labels, margin glossaries, table cells: four or more very short lines.
        j = i
        while j < len(lines) and lines[j].page == line.page and _is_label(lines[j].text, max_words):
            j += 1
        if j - i >= 4:
            i = j
            continue
        if i + 1 < len(lines) and (line.text.lower(), lines[i + 1].text.lower()) in _ICON_LABELS:
            i += 2
            continue
        kept.append(line)
        i += 1
    return kept


def clean_lines(pages: list[list[Line]], running: dict[str, int], title_keys: set[str],
                language: str) -> list[Line]:
    """Content lines of a chapter in reading order."""
    vocabulary = _vocabulary(pages)
    measured = [line for page in pages for line in page if len(line.text) >= 30]
    soft_wrapped = bool(measured) and sum(line.soft for line in measured) / len(measured) >= 0.3
    out: list[Line] = []
    for number, page in enumerate(pages):
        edge = set(_edge_lines(page))
        kept: list[Line] = []
        i = 0
        while i < len(page):
            line = page[i]
            text = line.text
            key = line_key(text)
            if i in edge and key in running:
                i += 1
                continue
            if number == 0 and key in title_keys:
                i += 1
                continue
            if number == 0 and title_keys:
                # The opener prints a long title over two or three lines.
                wrapped = next((n for n in (2, 3) if i + n <= len(page)
                                and line_key(" ".join(l.text for l in page[i:i + n])) in title_keys), 0)
                if wrapped:
                    i += wrapped
                    continue
            # Drop cap: "W" on its own line, then "e use various materials ...".
            if len(text) == 1 and text.isupper() and i + 1 < len(page) and _starts_lower(page[i + 1].text):
                following = page[i + 1]
                first = (_LATIN_WORD.match(following.text) or [""])[0].lower()
                known = first in ("a", "i") or (len(first) > 1 and vocabulary[first] >= 2)
                if first and not known:
                    kept.append(Line(text + following.text, following.soft, line.page))
                    i += 2
                    continue
            if not is_noise_line(text):
                kept.append(line)
            i += 1
        out.extend(_drop_labels_and_captions(kept, language, soft_wrapped))
    return out


def _join(current: str, addition: str, vocabulary: Counter[str]) -> str:
    if current.endswith("-") and len(current) > 1 and current[-2].isalpha():
        if addition[:1].islower() and current[-2].isascii():
            left = re.search(r"[A-Za-z]+$", current[:-1])
            right = _LATIN_WORD.match(addition)
            if left and right:
                a, b = left.group(0).lower(), right.group(0).lower()
                compound = vocabulary[a + b] == 0 and vocabulary[a] >= 2 and vocabulary[b] >= 2
                if not compound:
                    return current[:-1] + addition      # "informa-" + "tion"
        return current + addition                       # "three-" + "dimensional"
    return current + " " + addition


def lines_to_paragraphs(lines: list[Line], vocabulary: Counter[str] | None = None) -> list[str]:
    """Rebuild paragraphs from typeset lines, de-hyphenating line breaks."""
    if not lines:
        return []
    if vocabulary is None:
        vocabulary = Counter()
        for line in lines:
            vocabulary.update(w.lower() for w in _LATIN_WORD.findall(line.text))
    measured = [line for line in lines if len(line.text) >= 30]
    soft_wrapped = bool(measured) and sum(line.soft for line in measured) / len(measured) >= 0.3
    lengths = sorted(len(line.text) for line in lines)
    width = lengths[int(len(lengths) * 0.9)] if lengths else 0

    def breaks_after(a: Line, b: Line) -> bool:
        if _LIST_START.match(b.text):
            return True
        if soft_wrapped:
            if a.soft:
                return False
            return ends_sentence(a.text) or (len(a.text) <= 64 and not _starts_lower(b.text))
        if ends_sentence(a.text):
            return len(a.text) < 0.75 * width
        devanagari, latin = script_counts(a.text)
        if devanagari > latin:
            return len(a.text) <= 25 and a.text[-1] not in ",;"
        return is_heading_like(a.text, b.text) and _is_title_cased(a.text)

    paragraphs: list[str] = []
    current = lines[0].text
    for previous, line in zip(lines, lines[1:]):
        if breaks_after(previous, line):
            paragraphs.append(current)
            current = line.text
        else:
            current = _join(current, line.text, vocabulary)
    paragraphs.append(current)
    return [re.sub(r"\s+", " ", p).strip() for p in paragraphs if p.strip()]


# =============================================================================================
# Sentences and chunks
# =============================================================================================

_SENTENCE_END = re.compile(r"([.?!\u0964\u0965]+[\"'\u201d\u2019)\]]*)\s+")
_ABBREVIATIONS = frozenset(
    "fig figs dr mr mrs ms prof st vs viz eq eqs sec vol pp cf al jr sr ltd govt dept approx e.g i.e "
    "a.m p.m b.c a.d c.e b.c.e lt hon rev smt".split())


def split_sentences(paragraph: str) -> list[str]:
    """Split on . ? ! । ॥ — but not after abbreviations, initials, list numbers or decimals."""
    sentences: list[str] = []
    start = 0
    for match in _SENTENCE_END.finditer(paragraph):
        following = paragraph[match.end():match.end() + 1]
        if not following or following.islower():
            continue
        candidate = paragraph[start:match.end(1)].strip()
        if match.group(1)[0] == ".":
            body = candidate[:len(candidate) - len(match.group(1))]
            if len(candidate) <= 5:
                continue                                    # "1." "(a)." "Q.7."
            last = body.split()[-1] if body.split() else ""
            word = last.lstrip("([\"'\u201c\u2018").casefold()
            if word in _ABBREVIATIONS:
                continue
            if len(word) == 1 and word.isalpha() and last[-1].isupper():
                continue                                    # initials: "A. P. J. Abdul Kalam"
        sentences.append(candidate)
        start = match.end()
    tail = paragraph[start:].strip()
    if tail:
        sentences.append(tail)
    return sentences


def _split_long(sentence: str) -> list[str]:
    """A run-on "sentence" (usually list or table debris) cut at clause boundaries, then spaces."""
    if len(sentence) <= SENTENCE_MAX:
        return [sentence]
    pieces: list[str] = []
    rest = sentence
    while len(rest) > SENTENCE_MAX:
        window = rest[:SENTENCE_MAX]
        cut = max(window.rfind("; "), window.rfind(": "), window.rfind(", "))
        if cut < SENTENCE_MAX // 3:
            cut = window.rfind(" ")
        if cut <= 0:
            cut = SENTENCE_MAX - 1
        pieces.append(rest[:cut + 1].strip())
        rest = rest[cut + 1:].strip()
    if rest:
        pieces.append(rest)
    return [p for p in pieces if p]


def _render(units: list[tuple[str, int]]) -> str:
    parts: list[str] = []
    for index, (sentence, paragraph) in enumerate(units):
        if index:
            parts.append(" " if units[index - 1][1] == paragraph else "\n")
        parts.append(sentence)
    return "".join(parts)


def _size(units: list[tuple[str, int]]) -> int:
    return sum(len(sentence) for sentence, _ in units) + max(0, len(units) - 1)


def chunk_units(paragraphs: list[str]) -> list[list[tuple[str, int]]]:
    """Chunks as lists of (sentence, paragraph index). See chunk_paragraphs."""
    units: list[tuple[str, int]] = []
    for index, paragraph in enumerate(paragraphs):
        for sentence in split_sentences(paragraph):
            units.extend((piece, index) for piece in _split_long(sentence))

    chunks: list[list[tuple[str, int]]] = []
    current: list[tuple[str, int]] = []
    fresh = 0          # sentences in `current` that are not the overlap carried from the last chunk

    def close() -> None:
        nonlocal current, fresh
        chunks.append(current)
        last = current[-1]
        current = [last] if len(current) >= 2 and len(last[0]) <= OVERLAP_MAX else []
        fresh = 0

    for position, unit in enumerate(units):
        if fresh and _size(current) + 1 + len(unit[0]) > CHUNK_MAX and _size(current) >= CHUNK_FLOOR:
            close()
        if current and not fresh and _size(current) + 1 + len(unit[0]) > CHUNK_MAX:
            current = []                                   # the overlap would push a long sentence over
        current.append(unit)
        fresh += 1
        paragraph_ends = position + 1 == len(units) or units[position + 1][1] != unit[1]
        size = _size(current)
        if (size >= CHUNK_MIN and paragraph_ends) or size >= CHUNK_MAX:
            close()

    if fresh:
        tail = current[len(current) - fresh:]
        if chunks and _size(tail) < TAIL_MIN and _size(chunks[-1]) + 1 + _size(tail) <= CHUNK_TAIL_MAX:
            chunks[-1] = chunks[-1] + tail
        else:
            chunks.append(current)
    return chunks


def chunk_paragraphs(paragraphs: list[str]) -> list[str]:
    """Chunks of roughly CHUNK_MIN..CHUNK_MAX characters.

    Sentences are never cut; a chunk prefers to end where a paragraph ends; each chunk starts
    with the last sentence of the one before it. Paragraph breaks survive as "\\n".
    """
    return [_render(units) for units in chunk_units(paragraphs)]


# ---- which chunks are worth indexing? -----------------------------------------------------------

_LIST_MARK = re.compile(r"(?:^|(?<=[\s\n]))(?:\(?\d{1,2}[.)]|\((?:[ivx]{1,4}|[a-zA-Z])\)|[a-z]\)|Q\.?\s?\d{1,2}\.?)(?=\s)")
_EXERCISE_CUES = re.compile(
    r"fill in the blanks?|match the (?:following|columns?)|true or false|choose the correct|tick \(|"
    r"answer the following|state whether|give reasons?|write short notes?|find the value|solve the following|"
    r"multiple choice|in your notebook|complete the (?:table|sentences?|following)|rewrite the|"
    r"which of the following|discuss (?:in|with) (?:your|the|class|groups?|pairs?)|share your|"
    r"\u0930\u093f\u0915\u094d\u0924 \u0938\u094d\u0925\u093e\u0928|\u0938\u0939\u0940 \u0935\u093f\u0915\u0932\u094d\u092a|"
    r"\u0909\u0924\u094d\u0924\u0930 \u0926\u0940\u091c\u093f\u090f|\u0909\u0924\u094d\u0924\u0930 \u0932\u093f\u0916\u093f\u090f",
    re.IGNORECASE)


def low_value_reason(text: str) -> str | None:
    """Why a chunk should not be indexed, or None when it is real explanatory text."""
    if len(text) < CHUNK_KEEP_MIN:
        return "short"
    if bad_char_share(text) > 0.05:
        return "garbled"
    visible = text.replace(" ", "").replace("\n", "")
    letters = sum(ch.isalpha() or unicodedata.category(ch)[0] == "M" for ch in visible)
    if letters / len(visible) < 0.6:
        return "numeric"
    words = _WORD.findall(text)
    if len(words) < 30:
        return "short"
    devanagari, latin = script_counts(text)
    share = stop_word_share(text)
    if share < (0.1 if devanagari > latin else 0.2):
        return "not_prose"       # labels, index and table fragments, mis-decoded fonts
    blanks = text.count(BLANK)
    marks = len(_LIST_MARK.findall(text))
    sentences = [s for paragraph in text.split("\n") for s in split_sentences(paragraph)]
    questions = sum(s.rstrip(_CLOSERS).endswith("?") for s in sentences)
    cues = len(_EXERCISE_CUES.findall(text))
    question_share = questions / len(sentences) if sentences else 0.0
    if blanks >= 3:
        return "exercise"
    if marks >= 3 and question_share >= 0.4:
        return "exercise"
    if questions >= 4 and question_share >= 0.6:
        return "exercise"
    if cues >= 2 or (cues and (marks >= 3 or blanks >= 2 or question_share >= 0.4)):
        return "exercise"
    if marks * 100 / len(words) >= 7:
        return "exercise"        # mostly numbering: answer keys, option lists
    return None


def estimate_tokens(text: str) -> int:
    """Rough LLM token count: about 4 characters per token in English, 3 in Devanagari."""
    devanagari, latin = script_counts(text)
    return -(-len(text) // (3 if devanagari > latin else 4))


# =============================================================================================
# One chapter
# =============================================================================================

@dataclasses.dataclass
class ChapterResult:
    code: str
    chapter: int
    grade: int
    subject: str
    book: str
    language: str
    title: str = ""
    chunks: list[str] = dataclasses.field(default_factory=list)
    rejected: str | None = None
    skipped: Counter = dataclasses.field(default_factory=Counter)


def reject_reason(raw_text: str, clean_text: str, language: str) -> str | None:
    """KRD §10.2: is this chapter real language? Returns the reason it is not, or None."""
    if len(raw_text.strip()) < MIN_CHAPTER_CHARS:
        return "too_short"
    if bad_char_share(raw_text) > 0.3:
        return "garbled"
    devanagari, latin = script_counts(raw_text)
    letters = devanagari + latin
    if letters < MIN_CHAPTER_CHARS // 2:
        return "garbled"
    if language == "hi" and devanagari / letters < 0.5:
        return "legacy_hindi_font"       # Kruti Dev / Chanakya style fonts extract as Latin gibberish
    if language != "hi" and latin / letters < 0.5:
        return "not_latin"
    if len(clean_text) < MIN_CHAPTER_CHARS:
        return "too_short"
    if stop_word_share(clean_text) < (0.05 if language == "hi" else 0.12):
        return "not_language"
    return None


def process_chapter(record: dict) -> ChapterResult:
    """Raw chapter JSON -> title and chunks, or a rejection reason. Pure: no I/O."""
    language = str(record.get("language") or "en")
    result = ChapterResult(
        code=str(record["code"]), chapter=int(record["chapter"]), grade=int(record["grade"]),
        subject=str(record["subject"]).strip(), book=str(record["book"]).strip(), language=language)
    raw_pages = [p for p in record.get("pages") or [] if isinstance(p, str)]
    pages = prepare_pages(raw_pages, language)
    raw_text = "\n".join(line.text for page in pages for line in page)
    if not raw_text.strip():
        result.rejected = "too_short"
        return result
    devanagari, latin = script_counts(raw_text)
    if language != "hi" and devanagari > latin:
        # A Hindi-medium book catalogued as English. (The reverse is never assumed: Latin
        # letters in a Hindi book are a legacy font, not English.)
        language = result.language = "hi"
        pages = prepare_pages(raw_pages, language)
        raw_text = "\n".join(line.text for page in pages for line in page)

    running = find_running_keys(pages)
    result.title, title_keys = detect_title(pages, result.chapter, result.book, result.subject, language, running)
    lines = clean_lines(pages, running, title_keys, language)
    paragraphs = lines_to_paragraphs(lines, _vocabulary(pages))
    clean_text = "\n".join(paragraphs)

    # Garbling is judged on the text as extracted (before bad lines were dropped), length on what is left.
    result.rejected = reject_reason(raw_text, clean_text, language)
    if result.rejected:
        return result

    seen: set[str] = set()
    for chunk in chunk_paragraphs(paragraphs):
        reason = low_value_reason(chunk)
        if reason:
            result.skipped[reason] += 1
            continue
        text = "\n".join(" ".join(part.replace(BLANK, " ").split()) for part in chunk.split("\n"))
        text = re.sub(r" ([,.;?!])", r"\1", text)
        if text in seen:
            result.skipped["duplicate"] += 1
            continue
        seen.add(text)
        result.chunks.append(text)
    if not result.chunks:
        result.rejected = "no_usable_text"
    return result


# =============================================================================================
# The pack file
# =============================================================================================

SCHEMA = """
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE chunks(
  id INTEGER PRIMARY KEY,
  grade INTEGER NOT NULL, subject TEXT NOT NULL, book TEXT NOT NULL, code TEXT NOT NULL,
  chapter INTEGER NOT NULL, chapter_title TEXT NOT NULL, language TEXT NOT NULL,
  text TEXT NOT NULL
);
CREATE VIRTUAL TABLE chunks_fts USING fts4(
  content="chunks", text, chapter_title, subject, tokenize=unicode61
);
"""


def chapter_files(text_dir: Path, only: set[str] | None = None) -> list[Path]:
    """Complete chapter files, in a stable order. Half-written *.part files are never matched."""
    files = [p for p in text_dir.glob("*/*.json") if p.is_file() and (not only or p.parent.name in only)]
    return sorted(files, key=lambda p: (p.parent.name, p.name))


def load_chapter(path: Path) -> dict | None:
    try:
        record = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(record, dict) or not isinstance(record.get("pages"), list):
            return None
        if any(not str(record.get(key) or "").strip() for key in ("code", "subject", "book")):
            return None
        record["chapter"] = int(record["chapter"])
        record["grade"] = int(record["grade"])
        return record
    except (OSError, ValueError, KeyError, TypeError):
        return None


def built_at(files: list[Path]) -> str:
    epoch = os.environ.get("SOURCE_DATE_EPOCH")
    if epoch and epoch.isdigit():
        stamp = int(epoch)
    else:
        stamp = int(max((p.stat().st_mtime for p in files), default=0))
    return datetime.datetime.fromtimestamp(stamp, datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def write_pack(results: list[ChapterResult], out: Path, built: str) -> dict:
    """Write the pack next to `out`, verify it, then rename it into place. Returns the meta values."""
    accepted = sorted((r for r in results if not r.rejected),
                      key=lambda r: (r.grade, r.subject, r.code, r.chapter))
    rows = [(r.grade, r.subject, r.book, r.code, r.chapter, r.title, r.language, text)
            for r in accepted for text in r.chunks]
    tokens = [estimate_tokens(row[-1]) for row in rows]
    meta = {
        "schema_version": SCHEMA_VERSION,
        "built_at": built,
        "books": len({r.code for r in accepted}),
        "chapters": len(accepted),
        "chunks": len(rows),
        "avg_chunk_tokens": round(sum(tokens) / len(tokens)) if tokens else 0,
    }

    out.parent.mkdir(parents=True, exist_ok=True)
    temporary = out.with_name(f"{out.name}.tmp-{os.getpid()}")
    temporary.unlink(missing_ok=True)
    try:
        connection = sqlite3.connect(temporary, isolation_level=None)
        try:
            connection.execute("PRAGMA page_size = 4096")
            connection.execute("PRAGMA journal_mode = OFF")     # also keeps the file out of WAL mode
            connection.execute("PRAGMA synchronous = OFF")
            connection.executescript(SCHEMA)
            connection.execute("BEGIN")
            connection.executemany(
                "INSERT INTO chunks(id, grade, subject, book, code, chapter, chapter_title, language, text) "
                "VALUES (?,?,?,?,?,?,?,?,?)",
                [(index, *row) for index, row in enumerate(rows, start=1)])
            connection.execute("INSERT INTO chunks_fts(docid, text, chapter_title, subject) "
                               "SELECT id, text, chapter_title, subject FROM chunks ORDER BY id")
            connection.executemany("INSERT INTO meta(key, value) VALUES (?, ?)",
                                   [(key, str(value)) for key, value in meta.items()])
            connection.execute("COMMIT")
            connection.execute("INSERT INTO chunks_fts(chunks_fts) VALUES('optimize')")
            connection.execute("VACUUM")
            check = connection.execute("PRAGMA integrity_check").fetchone()[0]
            indexed = connection.execute("SELECT count(*) FROM chunks_fts_docsize").fetchone()[0]
            if check != "ok" or indexed != len(rows):
                raise RuntimeError(f"pack failed verification: integrity={check} indexed={indexed}/{len(rows)}")
        finally:
            connection.close()
        with open(temporary, "rb") as handle:
            os.fsync(handle.fileno())
        os.replace(temporary, out)
    except BaseException:
        temporary.unlink(missing_ok=True)
        raise
    return meta


def build(text_dir: Path, out: Path, only: set[str] | None = None, quiet: bool = False) -> dict:
    """Build the pack from every complete chapter file under `text_dir`. Returns a summary."""
    files = chapter_files(text_dir, only)
    results: list[ChapterResult] = []
    rejections: list[tuple[str, str]] = []
    for path in files:
        record = load_chapter(path)
        if record is None:
            rejections.append((path.stem, "unreadable"))
            continue
        try:
            result = process_chapter(record)
        except Exception as error:      # one odd chapter must not sink a two-hour pipeline
            rejections.append((path.stem, f"error:{type(error).__name__}"))
            continue
        results.append(result)
        if result.rejected:
            rejections.append((f"{result.code}{result.chapter:02d}", result.rejected))
    if not quiet:
        for name, reason in rejections:
            print(f"  REJECT {name} {reason}", flush=True)

    meta = write_pack(results, out, built_at(files))
    accepted = [r for r in results if not r.rejected]
    sizes = [len(text) for r in accepted for text in r.chunks]
    skipped: Counter = Counter()
    for r in accepted:
        skipped.update(r.skipped)
    fallback_titles = sum(1 for r in accepted if r.title == f"Chapter {r.chapter}")
    return {
        **meta,
        "files": len(files),
        "rejected": len(rejections),
        "rejected_by_reason": dict(sorted(Counter(reason for _, reason in rejections).items())),
        "rejected_books": len({r.code for r in results} - {r.code for r in accepted}),
        "skipped_chunks": dict(sorted(skipped.items())),
        "untitled_chapters": fallback_titles,
        "avg_chunk_chars": round(sum(sizes) / len(sizes)) if sizes else 0,
        "min_chunk_chars": min(sizes, default=0),
        "max_chunk_chars": max(sizes, default=0),
        "file_bytes": out.stat().st_size,
        "path": str(out),
    }


def print_summary(summary: dict) -> None:
    megabytes = summary["file_bytes"] / (1024 * 1024)
    print("NCERT pack built")
    print(f"  file        {summary['path']}  ({megabytes:.1f} MB)")
    print(f"  built_at    {summary['built_at']}")
    print(f"  books       {summary['books']}  ({summary['rejected_books']} books had no usable chapter)")
    print(f"  chapters    {summary['chapters']} accepted, {summary['rejected']} rejected, "
          f"{summary['files']} read")
    for reason, count in summary["rejected_by_reason"].items():
        print(f"    rejected  {reason}: {count}")
    print(f"  chunks      {summary['chunks']}  (avg {summary['avg_chunk_chars']} chars, "
          f"~{summary['avg_chunk_tokens']} tokens; min {summary['min_chunk_chars']}, "
          f"max {summary['max_chunk_chars']})")
    for reason, count in summary["skipped_chunks"].items():
        print(f"    skipped   {reason}: {count}")
    print(f"  untitled    {summary['untitled_chapters']} chapters fell back to \"Chapter <n>\"")


def print_stats(pack: Path) -> int:
    """Statistics of an existing pack, read back from the file itself."""
    if not pack.is_file():
        print(f"No pack at {pack}", file=sys.stderr)
        return 1
    connection = sqlite3.connect(f"file:{pack}?mode=ro", uri=True)
    try:
        meta = dict(connection.execute("SELECT key, value FROM meta"))
        print(f"Pack {pack}  ({pack.stat().st_size / (1024 * 1024):.1f} MB)")
        for key in ("schema_version", "built_at", "books", "chapters", "chunks", "avg_chunk_tokens"):
            print(f"  {key:<17}{meta.get(key, '?')}")
        average = connection.execute("SELECT avg(length(text)) FROM chunks").fetchone()[0] or 0
        print(f"  {'avg_chunk_chars':<17}{average:.0f}")
        print("  by class:")
        for grade, books, chapters, chunks in connection.execute(
                "SELECT grade, count(DISTINCT code), count(DISTINCT code || '/' || chapter), count(*) "
                "FROM chunks GROUP BY grade ORDER BY grade"):
            print(f"    class {grade:<3} {books:>3} books {chapters:>5} chapters {chunks:>6} chunks")
        print("  by language:")
        for language, chunks in connection.execute(
                "SELECT language, count(*) FROM chunks GROUP BY language ORDER BY language"):
            print(f"    {language:<9} {chunks:>6} chunks")
    except sqlite3.Error as error:
        print(f"Cannot read {pack}: {error}", file=sys.stderr)
        return 1
    finally:
        connection.close()
    return 0


def dump_chapter(text_dir: Path, code: str, chapter: int) -> int:
    path = text_dir / code / f"{code}{chapter:02d}.json"
    record = load_chapter(path)
    if record is None:
        print(f"Cannot read {path}", file=sys.stderr)
        return 1
    result = process_chapter(record)
    print(f"{code}{chapter:02d}  class {result.grade} {result.subject} | {result.book} | {result.language}")
    print(f"title: {result.title!r}   rejected: {result.rejected}   skipped: {dict(result.skipped)}")
    for index, chunk in enumerate(result.chunks, start=1):
        print(f"\n--- chunk {index} ({len(chunk)} chars)\n{chunk}")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build the NCERT content pack (docs/KRD.md §10.2).")
    parser.add_argument("--text-dir", type=Path, default=TEXT_DIR, help=f"extracted text (default {TEXT_DIR})")
    parser.add_argument("--out", type=Path, default=PACK_PATH, help=f"pack file (default {PACK_PATH})")
    parser.add_argument("--only", nargs="*", help="book codes to include, default all")
    parser.add_argument("--quiet", action="store_true", help="do not list each rejected chapter")
    parser.add_argument("--stats", action="store_true", help="print statistics of the existing pack and exit")
    parser.add_argument("--dump", nargs=2, metavar=("CODE", "CHAPTER"), help="print one chapter's title and chunks")
    args = parser.parse_args(argv)

    if args.stats:
        return print_stats(args.out)
    if args.dump:
        return dump_chapter(args.text_dir, args.dump[0], int(args.dump[1]))
    if not args.text_dir.is_dir():
        print(f"No extracted text at {args.text_dir}. Run ncert_ingest.py first.", file=sys.stderr)
        return 1
    summary = build(args.text_dir, args.out, set(args.only) if args.only else None, args.quiet)
    print_summary(summary)
    if not summary["chunks"]:
        print("The pack is empty: no chapter produced usable text.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
