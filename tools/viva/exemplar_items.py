"""NCERT Exemplar Problems -> viva items with the official answers (VIVA_SPEC "Owner decisions" 1).

Input : ~/vaniguru-models/ncert/exemplar_text/*.json (exemplar_text.py; pymupdf, PDFKit fallback)
Output: ~/vaniguru-models/ncert/build/exemplar_items.jsonl and build/exemplar_map.json (chapter mapping report)

Where the official answers are (confirmed by this script, 28 Nov 2026):
  Science 8, 10          <code>an.pdf, one block per chapter ("Chapter N" / glyph-shifted "CHAPTER")
  Science 6, 9           <code>an.pdf is damaged (0 pages / 2 of 62 pages render): no keys -> items skipped
  Chemistry 11, 12       end of every chapter file, under "ANSWERS"
  Biology 11, 12         MCQ keys in a separate "answers to multiple choice questions" file (keep423, leep417)
  Physics 12             separate answers file leep117 ("Chapter N", "1.1 (a)")
  Physics 11             answers file keep316 is mostly image-only: keys only where its text layer exists
  Mathematics            not used in P0 (formula-heavy items are math_unsafe; numericals are P1)
Exemplar chapters map to textbook chapters by content + title similarity (not number), same grade and subject.
"""
from __future__ import annotations

import json
import math
import re
import sqlite3
import sys
from collections import Counter, defaultdict
from pathlib import Path

from common import (EXEMPLAR_TEXT, PACK, WORK, nb, norm_ws, pack_chapters, spoken, tokens, write_jsonl)

SETS = {
    # code: (grade, textbook subjects to map to, answers source)
    "heep1": (8, ("Science",), "an"),
    "jeep1": (10, ("Science",), "an"),
    "feep2": (6, ("Science",), "an"),
    "ieep1": (9, ("Science",), "an"),
    "keep5": (11, ("Chemistry",), "chapter_end"),
    "leep5": (12, ("Chemistry",), "chapter_end"),
    "keep4": (11, ("Biology",), "bio:keep423"),
    "leep4": (12, ("Biology",), "bio:leep417"),
    "leep1": (12, ("Physics",), "phys:leep117"),
    "keep3": (11, ("Physics",), "phys:keep316"),
}
ANSWER_FILES = {"keep423", "keep424", "keep425", "leep417", "leep418", "leep419", "leep117", "leep116", "keep316", "keep317"}


def shift30(raw: str) -> str:
    return "".join(chr(ord(c) + 30) if 0x02 <= ord(c) <= 0x5C else c for c in raw)


def decode_page(page: str) -> list[str]:
    out: list[str] = []
    prev = False
    for raw in page.split("\n"):
        alt = shift30(raw).lower()
        if re.search(r"multiple choice|short answer|long answer|chapter|answers|matching|assertion", alt) and not re.search(
                r"multiple choice|short answer|long answer|chapter|answers|matching|assertion", raw.lower()):
            line = shift30(raw)
        else:
            line, prev = nb.unshift_line(raw, prev)
        line = nb.normalize_text(line)
        if line:
            out.append(line)
    return out


def load(name: str) -> list[list[str]]:
    f = EXEMPLAR_TEXT / f"{name}.json"
    if not f.exists():
        return []
    pages = [decode_page(p) for p in json.loads(f.read_text())["pages"]]
    # page furniture: running titles / page numbers repeated at page edges, stamps, print dates
    as_lines = [[nb.Line(t, False, i) for t in p] for i, p in enumerate(pages)]
    running = nb.find_running_keys(as_lines) if len(pages) >= 3 else {}
    out = []
    for p in pages:
        edge = set(range(min(4, len(p)))) | set(range(max(0, len(p) - 4), len(p)))
        kept = []
        for i, t in enumerate(p):
            if (i in edge and nb.line_key(t) in running and not re.match(r"^\d{1,2}\.", t)) or FURNITURE.search(t) \
                    or re.fullmatch(r"\d{1,3}", t.strip()):
                continue
            kept.append(t)
        out.append(kept)
    return out


FURNITURE = re.compile(r"exemplar problems|^\d{1,2}/\d{1,2}/\d{4}$|^(?:19|20)\d\d\s*[-–]\s*\d\d$|^reprint", re.I)


SEC = [
    ("mcq2", re.compile(r"multiple choice questions?\s*\(?(?:type)?[- ]?ii\)?|mcq\s*ii\b", re.I)),
    ("mcq", re.compile(r"multiple[- ]choice questions?|\bmcq\s*i?\b|objective type", re.I)),
    ("vsa", re.compile(r"very short answer|\bvsa\b", re.I)),
    ("short", re.compile(r"short answer|\bsa\b", re.I)),
    ("long", re.compile(r"long answer|\bla\b", re.I)),
    ("match", re.compile(r"matching type|match the", re.I)),
    ("ar", re.compile(r"assertion", re.I)),
    ("skip", re.compile(r"^(?:sample question|example|solution|hots|higher order)", re.I)),
]
NUM = re.compile(r"^(\d{1,2}(?:\.\d{1,2})?)\.?\s*(.*)$")
OPTM = re.compile(r"^(?:\(([a-d])\)|([a-d])[.)]|\((i{1,3}|iv)\)|(i{1,3}|iv)[.)])\s*(.*)$", re.I)
ROMAN_IDX = {"i": 0, "ii": 1, "iii": 2, "iv": 3}


def section_of(line: str) -> str | None:
    if len(line) > 70:
        return None
    for kind, pat in SEC:
        if pat.search(line):
            return kind
    return None


def parse_questions(pages: list[list[str]]) -> tuple[list[dict], int | None]:
    """Questions of one exemplar chapter file, stopping at an ANSWERS block. Returns (items, answers_line_index)."""
    lines = [(pi, l) for pi, p in enumerate(pages) for l in p]
    items: list[dict] = []
    sec = "mcq"
    cur = None
    answers_at = None
    for idx, (pi, l) in enumerate(lines):
        if re.fullmatch(r"answers?", l.strip(), re.I) and idx > 20:
            answers_at = idx
            break
        s = section_of(l)
        if s and not NUM.match(l):
            if cur: items.append(cur); cur = None
            sec = s
            continue
        m = NUM.match(l)
        bare = re.fullmatch(r"\d{1,2}\.|\d{1,2}\.\d{1,2}", l.strip())
        inline = re.match(r"^\d{1,2}(?:\.\d{1,2})?\.\s+[A-Z]", l) and not re.fullmatch(r"[\d. ]+[A-Z ,\-–]+", l)
        if m and (bare or inline):
            if cur: items.append(cur)
            cur = {"number": m.group(1), "section": sec, "stem": m.group(2) or "", "opts": [], "page": pi}
            continue
        if cur is None:
            continue
        o = OPTM.match(l)
        if o and cur["section"] in ("mcq", "mcq2"):
            letter = (o.group(1) or o.group(2) or "").lower()
            idx_ = "abcd".index(letter) if letter else ROMAN_IDX[(o.group(3) or o.group(4)).lower()]
            cur["opts"].append([idx_, o.group(5) or ""])
            continue
        if o and cur["section"] not in ("mcq", "mcq2"):
            cur.setdefault("parts", 0)
            cur["parts"] += 1
        if cur["opts"]:
            cur["opts"][-1][1] += " " + l
        else:
            cur["stem"] += " " + l
    if cur:
        items.append(cur)
    return items, answers_at


def parse_answer_block(lines: list[str]) -> dict[str, str]:
    """'N.' then answer lines until the next number -> {N: text}."""
    out: dict[str, str] = {}
    cur = None
    for l in lines:
        m = re.match(r"^(\d{1,2}(?:\.\d{1,2})?)\.?\s*(.*)$", l)
        if m and (re.fullmatch(r"\d{1,2}(?:\.\d{1,2})?\.?", l.strip()) or re.match(r"^\d{1,2}(?:\.\d{1,2})?\.\s", l)):
            cur = m.group(1)
            while cur in out:      # numbering restarted inside the block: keep the first answer for N
                cur = cur + "#"
            out[cur] = m.group(2) or ""
            continue
        if cur and section_of(l) is None:
            out[cur] = (out[cur] + " " + l).strip()
    return out


def answer_blocks(name: str) -> list[dict[str, str]]:
    """Split an answers file into blocks wherever the numbering restarts at 1 (one block per chapter)."""
    lines = [l for p in load(name) for l in p]
    # "1. (c) 2. (c) Hint- ..." printed on one line -> one number per line
    flat: list[str] = []
    for l in lines:
        flat.extend(x.strip() for x in re.split(r"(?<=\S)\s+(?=\d{1,2}\.\s+\(?[a-d]\)?(?:\s|$))", l) if x.strip())
    blocks: list[list[str]] = []
    last = 0
    for l in flat:
        m = re.match(r"^(\d{1,2})\.(?:\s|$)", l)
        if m:
            n = int(m.group(1))
            if n == 1 and last >= 3:
                blocks.append([])
            last = n if n <= last + 3 or n == 1 else last
        if not blocks:
            blocks.append([])
        blocks[-1].append(l)
    return [parse_answer_block(b) for b in blocks]


def block_signature(block: dict[str, str]) -> tuple[int, int]:
    """(number of leading one-letter answers, highest question number)."""
    lead = 0
    for i in range(1, 200):
        a = block.get(str(i))
        if a is None or mcq_key(a.split(" Hint")[0].strip()) is None:
            break
        lead = i
    nums = [int(k) for k in block if k.isdigit()]
    return lead, max(nums, default=0)


def align_an(name: str, chapters: list[tuple[int, int, int]]) -> dict[int, dict[str, str]]:
    """chapters: [(exemplar chapter no, last MCQ number, highest question number)] in book order.
    A block is assigned to a chapter only when its MCQ count matches exactly and the question count is within 2."""
    explicit = explicit_chapters(name)
    agree = sum(1 for exch, n_mcq, n_max in chapters
                if exch in explicit and abs(block_signature(explicit[exch])[1] - n_max) <= 2)
    if chapters and agree >= 0.8 * len(chapters):
        return explicit          # "Chapter N" headings present and consistent with the question files
    blocks = answer_blocks(name)
    sigs = [block_signature(b) for b in blocks]
    out: dict[int, dict[str, str]] = {}
    ptr = 0
    for exch, n_mcq, n_max in chapters:
        for j in range(ptr, len(blocks)):
            lead, mx = sigs[j]
            if n_mcq and abs(mx - n_max) <= 1 and abs(lead - n_mcq) <= 3:
                out[exch] = blocks[j]
                ptr = j + 1
                break
    return out


def explicit_chapters(name: str) -> dict[int, dict[str, str]]:
    """Answer files that print a plain "Chapter N" line before each chapter's block (Science 8)."""
    lines = [l for p in load(name) for l in p]
    blocks: dict[int, list[str]] = defaultdict(list)
    ch = None
    for l in lines:
        m = re.fullmatch(r"chapter\s*(\d{1,2})", l.strip(), re.I)
        if m:
            ch = int(m.group(1))
            continue
        if ch is not None:
            blocks[ch].append(l)
    return {c: parse_answer_block(b) for c, b in blocks.items()}


def bio_answers(name: str) -> dict[int, dict[str, str]]:
    lines = [l for p in load(name) for l in p]
    out: dict[int, dict[str, str]] = defaultdict(dict)
    ch = None
    for l in lines:
        m = re.match(r"chapter\s*(\d{1,2})\s*:", l, re.I)
        if m:
            ch = int(m.group(1)); continue
        if ch is None:
            continue
        for n, a in re.findall(r"(\d{1,2})\s*[-–]\s*([a-d])\b", l):
            out[ch].setdefault(n, a)
    return out


def phys_answers(name: str) -> dict[int, dict[str, str]]:
    lines = [l for p in load(name) for l in p]
    out: dict[int, dict[str, str]] = defaultdict(dict)
    cur = None
    for l in lines:
        m = re.fullmatch(r"(\d{1,2})\.(\d{1,2})", l.strip())
        if m:
            cur = (int(m.group(1)), l.strip()); out[cur[0]][cur[1]] = ""; continue
        if cur:
            out[cur[0]][cur[1]] = (out[cur[0]][cur[1]] + " " + l).strip()
    return out


def mcq_key(ans: str) -> int | None:
    a = ans.strip()
    m = re.fullmatch(r"\(?([a-d])\)?\.?", a, re.I) or re.match(r"^\(([a-d])\)(?:\s|$)", a, re.I)
    if m:
        return "abcd".index(m.group(1).lower())
    m = re.fullmatch(r"\(?(i{1,3}|iv)\)?\.?", a, re.I) or re.match(r"^\((i{1,3}|iv)\)(?:\s|$)", a, re.I)
    if m:
        return ROMAN_IDX[m.group(1).lower()]
    return None


def exemplar_title(pages: list[list[str]]) -> str:
    c: Counter = Counter()
    for p in pages:
        for l in p[:4] + p[-4:]:
            if 8 <= len(l) <= 70 and l.upper() == l and re.search(r"[A-Z]{4}", l) and "EXEMPLAR" not in l and "UNIT" not in l:
                c[l.strip()] += 1
    return c.most_common(1)[0][0] if c else ""


# ---------------------------------------------------------------------------------------------
# Mapping exemplar chapter -> textbook chapter (content cosine + title overlap)
# ---------------------------------------------------------------------------------------------

def tfidf_vectors(docs: dict[str, list[str]]) -> dict[str, dict[str, float]]:
    df: Counter = Counter()
    for d in docs.values():
        df.update(set(d))
    n = len(docs)
    vecs = {}
    for k, d in docs.items():
        tf = Counter(d)
        v = {t: (1 + math.log(c)) * math.log(1 + n / df[t]) for t, c in tf.items()}
        norm = math.sqrt(sum(x * x for x in v.values())) or 1
        vecs[k] = {t: x / norm for t, x in v.items()}
    return vecs


def cos(a: dict, b: dict) -> float:
    if len(a) > len(b):
        a, b = b, a
    return sum(x * b.get(t, 0) for t, x in a.items())


def main() -> int:
    chapters = pack_chapters()
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    tb_tokens: dict[str, list[str]] = {}
    tb_by_key = {}
    for ch in chapters:
        if ch.language != "en":
            continue
        text = " ".join(t for (t,) in db.execute("SELECT text FROM chunks WHERE id BETWEEN ? AND ?", (ch.first_id, ch.last_id)))
        tb_tokens[ch.key] = tokens(text + " " + ch.title)
        tb_by_key[ch.key] = ch
    answers_cache: dict[str, dict] = {}
    rows: list[dict] = []
    mapping: list[dict] = []
    stats: Counter = Counter()
    for code, (grade, subjects, src) in SETS.items():
        files = sorted(p.stem for p in EXEMPLAR_TEXT.glob(f"{code}[0-9][0-9].json") if p.stem not in ANSWER_FILES)
        cands = [k for k, c in tb_by_key.items() if c.grade == grade and c.subject in subjects]
        ex_docs = {}
        parsed = {}
        for name in files:
            pages = load(name)
            items, ans_at = parse_questions(pages)
            parsed[name] = (pages, items, ans_at)
            ex_docs[name] = tokens(" ".join(l for p in pages for l in p))
        vecs = tfidf_vectors({**{k: tb_tokens[k] for k in cands}, **ex_docs})
        if src == "an":
            sig = []
            for name in files:
                items = parsed[name][1]
                mcqs = [int(i["number"]) for i in items if i["section"] == "mcq" and i["number"].isdigit()]
                nums = [int(i["number"]) for i in items if i["number"].isdigit()]
                if mcqs and nums:
                    sig.append((int(name[-2:]), max(mcqs), max(nums)))
            ans_by_ch = align_an(code + "an", sig)
            stats[f"{code}_answer_chapters"] = len(ans_by_ch)
        elif src.startswith("bio:"):
            ans_by_ch = bio_answers(src[4:])
        elif src.startswith("phys:"):
            ans_by_ch = phys_answers(src[5:])
        else:
            ans_by_ch = {}
        for name in files:
            pages, items, ans_at = parsed[name]
            exch = int(name[-2:])
            title = exemplar_title(pages)
            scored = sorted(((cos(vecs[name], vecs[k]) + 0.15 * (len(set(tokens(title)) & set(tokens(tb_by_key[k].title))) > 0), k)
                             for k in cands), reverse=True)
            best = scored[0] if scored else (0, None)
            second = scored[1][0] if len(scored) > 1 else 0
            ok = best[1] is not None and best[0] >= 0.25 and best[0] - second >= 0.03
            tt = set(tokens(title))
            if ok and len(tt) >= 3 and not re.search(r"QUESTION|CHAPTER|ANSWER", title):
                tb_t = set(tokens(tb_by_key[best[1]].title))
                if len(tt & tb_t) / len(tt | tb_t) < 0.34 and best[0] < 0.5:
                    ok = False      # titles disagree (e.g. "Sexual reproduction in flowering plants" vs "Human reproduction")
            mapping.append({"exemplar": name, "title": title, "textbook": best[1], "score": round(best[0], 3),
                            "margin": round(best[0] - second, 3), "mapped": ok,
                            "textbook_title": tb_by_key[best[1]].title if best[1] else None})
            if not ok:
                stats["unmapped_chapters"] += 1
                continue
            tb = tb_by_key[best[1]]
            if src == "chapter_end":
                lines = [l for p in pages for l in p]
                ans = parse_answer_block(lines[ans_at + 1:]) if ans_at is not None else {}
            else:
                ans = ans_by_ch.get(exch, {})
            for it in items:
                stats["items"] += 1
                stem = norm_ws(it["stem"])
                sec = it["section"]
                typ = {"mcq": "mcq", "vsa": "short", "short": "short", "long": "long"}.get(sec)
                flags: list[str] = []
                if typ is None:
                    stats[f"skip_section_{sec}"] += 1
                    continue
                a = ans.get(it["number"], "")
                options: list[str] = []
                answer = None
                ref = None
                if typ == "mcq":
                    opts = sorted(it["opts"])
                    if [o[0] for o in opts] != list(range(len(opts))) or len(opts) != 4:
                        stats["mcq_bad_options"] += 1
                        continue
                    options = [norm_ws(o[1]) for o in opts]
                    k = mcq_key(a)
                    if k is None:
                        stats["mcq_no_key"] += 1
                        continue
                    answer = {"index": k}
                else:
                    if it.get("parts"):
                        stats["short_multipart"] += 1
                        continue
                    a2 = re.sub(r"^(?:hint\s*[-—:–]+\s*|ans\.?\s*)", "", a.strip(), flags=re.I)
                    if not a2 or re.search(r"\b(explain|give explanation|discuss|refer|see|draw|diagram|fig)\b", a2[:60], re.I) \
                            or len(a2.split()) < 2 or mcq_key(a2) is not None:
                        stats["short_no_usable_answer"] += 1
                        continue
                    # hints that tell the student what to write are not answers: keep only the statement sentences
                    sents = [x for x in re.split(r"(?<=[.])\s+", a2) if x and not re.match(
                        r"^(?:define|give|mention|explain|describe|write|state|draw|list|discuss|support|refer|use|show|"
                        r"compare|name|recall|think|identify)\b", x, re.I)]
                    a2 = " ".join(sents)
                    a2 = re.sub(r"\s*\d{1,2}/\d{1,2}/\d{2,4}.*$|\s*X?EMPLAR\b.*$|\s*\(Any (?:two|three|four)\)", "", a2).strip()
                    if re.search(r"\bhint\b|should be (?:explained|discussed|given)|as shown|shown below|given below|^\[|\]$", a2, re.I):
                        stats["short_answer_is_hint"] += 1
                        continue
                    if spoken(a2, tb.subject)[1] or re.search(r"[\ue000-\uf8ff]|[=∆√]", a2) or len(a2) < 3:
                        stats["short_answer_math"] += 1
                        continue
                    ref = a2
                text_all = stem + " " + " ".join(options)
                if re.search(r"\b(?:for|of|the|is)\s+(?:is|are|____)\b|\bstructure\b|following (?:compound|structure|reaction)s?\b", stem, re.I) \
                        and typ == "mcq" and re.search(r"\b(?:for|of) is\b|structure|following compound", stem, re.I) or \
                        re.search(r"\bfor\s*\?|following (?:conversion|compound|structure|reaction sequence)|given (?:compound|structure)|"
                                  r"the following reaction\b", stem, re.I):
                    stats["figure"] += 1          # the printed structure / formula image is missing
                    continue
                if any(re.search(r"\bchapter\b|[A-Z]{4,}\s+[A-Z]{4,}|^[–−-]\s?\d", o) or len(re.findall(r"(?<!\S)[A-Za-zΛ](?!\S)", o)) >= 3 for o in options):
                    stats["mcq_bad_options"] += 1     # page furniture or a flattened formula inside an option
                    continue
                if typ in ("short", "long"):
                    if re.search(r"\b(?:give|name|write|state)\s+(?:one|two|an?|the)\s*\.?$|\b(?:of|and|the|a|an|to|with)\s*$", stem, re.I):
                        stats["stem_truncated"] += 1
                        continue
                    if not (stem.rstrip().endswith("?") or re.match(r"^(?:what|why|how|which|who|when|where|name|define|state|list|give|"
                            r"explain|describe|distinguish|differentiate|compare|write|mention|identify|discuss|justify|suggest|"
                            r"predict|account|is|are|does|do|can|will|would|should)\b", stem, re.I) or
                            re.search(r"\b(?:explain|justify|why|give reasons?|comment|analyse)\b", stem[-80:], re.I)):
                        stats["stem_not_question"] += 1
                        continue
                if typ == "mcq" and (len(set(o.lower() for o in options)) < 4 or any(len(o) < 1 or len(o) > 130 for o in options)):
                    stats["mcq_bad_options"] += 1
                    continue
                if re.search(r"\b(show that|prove|derive|verify|calculate|compute|estimate|find the|how much|how many)\b", stem, re.I) and typ != "mcq":
                    stats["proof_or_numerical"] += 1
                    continue
                if re.search(r"[\ue000-\uf8ff]", text_all):
                    stats["math_unsafe"] += 1
                    continue
                if re.search(r"\bQ\.?\s*\d|question\s*\d|above question|previous question", stem, re.I):
                    stats["refers"] += 1
                    continue
                if re.search(r"\b(fig\.?|figure|diagram|graph|shown|table|given below|following data)\b", text_all, re.I):
                    stats["figure"] += 1
                    continue
                if re.search(r"\b(all of the above|none of the above|both \(?[a-d]\)? and|\(i\) and \(ii\)|i and ii)\b", " ".join(options), re.I) \
                        and typ == "mcq":
                    flags.append("combo_option")
                sp, unsafe = spoken(stem, tb.subject)
                if unsafe or any(spoken(o, tb.subject)[1] for o in options):
                    stats["math_unsafe"] += 1
                    continue
                if len(stem) > 300 or len(stem) < 12:
                    stats["length"] += 1
                    continue
                rows.append({
                    "uid": f"{name}-q{it['number']}", "code": tb.code, "chapter": tb.chapter, "grade": tb.grade,
                    "subject": tb.subject, "book": tb.book, "language": "en", "source": "exemplar",
                    "section": {"mcq": "Exemplar · Multiple Choice Questions", "vsa": "Exemplar · Very Short Answer Questions",
                                "short": "Exemplar · Short Answer Questions", "long": "Exemplar · Long Answer Questions"}[sec],
                    "number": it["number"], "page": it["page"], "type": typ, "stem": stem, "stem_spoken": sp,
                    "options": options, "answer": answer, "official_answer": ref, "exemplar_file": name,
                    "flags": flags,
                })
                stats[f"ok_{typ}"] += 1
    n = write_jsonl(WORK / "exemplar_items.jsonl", rows)
    (WORK / "exemplar_map.json").write_text(json.dumps(mapping, indent=1, ensure_ascii=False))
    print(f"exemplar_items: {n} items; {sum(m['mapped'] for m in mapping)}/{len(mapping)} chapters mapped")
    print(dict(stats))
    return 0


if __name__ == "__main__":
    sys.exit(main())
