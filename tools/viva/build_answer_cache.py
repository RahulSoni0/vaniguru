"""Answer cache: short, grounded spoken answers for common questions (NCERT in-text questions and key definitions).

Two sources, both cited:
  1. shipped viva items with a reference answer (in-text and exercise questions, Exemplar official answers);
  2. definitions printed in the chapter: "<subject> is called <term>", "<term> is defined as / is known as ...",
     Hindi "... को <term> कहते हैं" -> question "What is <term>?" / "<term> क्या है?", answer = that sentence.
Output: ~/vaniguru-models/ncert/build/answer_cache.jsonl
"""
from __future__ import annotations

import re
import sqlite3
import sys
from collections import Counter

from common import (spoken, PACK, WORK, ChunkIndex, chapter_chunks, norm_ws, pack_chapters, prose_sentences, read_jsonl,
                    tokens, write_jsonl)

SHIP_BLOCK = {"needs_review", "figure", "activity", "math_unsafe"}
CALLED = re.compile(r"^(?!(?:this|it|these|those|such|that|they|he|she|we)\b)(?P<body>.{20,220}?)\s+(?:is|are)\s+"
                    r"(?:called|known as|termed)\s+(?:the\s+|an?\s+)?(?P<term>[A-Za-z][\w’'\- ]{2,40}?)\s*[.,(]", re.I)
DEFINED = re.compile(r"^(?:the\s+|an?\s+)?(?P<term>[A-Za-z][\w’'\- ]{2,40}?)\s+(?:is|are)\s+(?:defined as|known as)\s+(?P<body>.{12,220})$", re.I)
HI_CALLED = re.compile(r"(?P<body>.{10,200}?)\s+को\s+(?P<term>[ऀ-ॿ ]{2,30}?)\s+(?:कहते हैं|कहा जाता है)")
MAX_PER_CHAPTER = 12


def qkey(q: str) -> str:
    return " ".join(sorted(set(tokens(q))))


def main() -> int:
    items = read_jsonl(WORK / "items.keyed.jsonl")
    rows = []
    stats: Counter = Counter()
    for it in items:
        if set(it["flags"]) & SHIP_BLOCK or not it.get("ref_answer") or it["type"] not in ("short", "long"):
            continue
        rows.append({"grade": it["grade"], "subject": it["subject"], "book": it["book"], "code": it["code"],
                     "chapter": it["chapter"], "language": it["language"],
                     "kind": "exemplar" if it["source"] == "exemplar" else it["source"],
                     "question": it["stem"], "question_key": qkey(it["stem"]), "answer": it["ref_answer"],
                     "support": it["support"], "support_chunk": it.get("support_chunk"), "item_uid": it["uid"]})
        stats["from_items"] += 1
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    for n, ch in enumerate(pack_chapters()):
        idx = ChunkIndex(chapter_chunks(db, ch))
        seen: set[str] = set()
        count = 0
        for s in prose_sentences(ch):
            if count >= MAX_PER_CHAPTER:
                break
            t = s.text
            if len(t) > 260 or "?" in t:
                continue
            term, q = None, None
            if ch.language == "hi":
                m = HI_CALLED.search(t)
                if m and len(m.group("term").split()) <= 3:
                    term = m.group("term").strip()
                    q = f"{term} क्या है?"
            else:
                m = DEFINED.match(t) or CALLED.match(t)
                if m:
                    term = m.group("term").strip(" ’'")
                    if len(term.split()) > 4 or len(tokens(term)) == 0 or len(tokens(m.group("body"))) < 3:
                        term = None
                    elif re.search(r"\b(and|or|which|that|when|where|because)\b", term, re.I) or \
                            re.match(r"(?:these|this|those|such|it|they)\b", term, re.I):
                        term = None
                    elif spoken(t, ch.subject)[1] or re.search(r"[=Ñ\ue000-\uf8ff]|\b[a-z]\s[a-z]\s[a-z]\b", t):
                        term = None     # formula debris cannot be spoken
                    else:
                        plural = term.lower().endswith("s") and not re.search(r"(ss|us|is|sis)$", term.lower())
                        q = f"What are {term}?" if plural else f"What is {term}?"
            if not term or term.lower() in seen:
                continue
            seen.add(term.lower())
            chunk = idx.find(t)
            if chunk is None:
                continue        # keep only definitions the phone can cite from a pack chunk
            rows.append({"grade": ch.grade, "subject": ch.subject, "book": ch.book, "code": ch.code, "chapter": ch.chapter,
                         "language": ch.language, "kind": "definition", "question": q, "question_key": qkey(q),
                         "answer": norm_ws(t), "support": norm_ws(t), "support_chunk": chunk, "item_uid": None})
            count += 1
            stats["definitions"] += 1
        if n % 200 == 0:
            print(f"  {n} {ch.key}", flush=True)
    write_jsonl(WORK / "answer_cache.jsonl", rows)
    print(f"answer cache: {len(rows)} rows {dict(stats)}; chapters with >=1: {len({(r['code'], r['chapter']) for r in rows})}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
