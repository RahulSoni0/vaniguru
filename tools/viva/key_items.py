"""Stages 2-4 (VIVA_SPEC §3.4): ground every item in its chapter, write the key, verify it.

Key priority (owner decision 1): the official Exemplar answer first; for textbook items the key is written at build
time from the chapter text only (extractive: the supporting sentence is quoted, the key is taken from it), and
hand-authored keys in tools/viva/authored/*.json override both. Every key cites a verbatim chapter sentence.

Input : build/raw_items.jsonl (extract_textbook.py), build/exemplar_items.jsonl (exemplar_items.py),
        tools/viva/authored/*.json
Output: build/items.keyed.jsonl  (all items, with flags; the pack writer ships only clean rows)
"""
from __future__ import annotations

import json
import re
import sqlite3
import sys
from collections import Counter, defaultdict
from pathlib import Path

from common import (BM25, PACK, TOOLS, WORK, Chapter, ChunkIndex, chapter_chunks, coverage, norm_ws, pack_chapters,
                    prose_sentences, raw_haystack, read_jsonl, tokens, write_jsonl, load_raw)
from extract_textbook import DROP
from lexicon import NEGATIONS, aliases_for, contradictions_for, stt_variants

AUTHORED = TOOLS / "viva" / "authored"
SHIP_BLOCK = {"needs_review", "figure", "activity", "math_unsafe"}


def clip_words(s: str, n: int) -> str:
    w = s.split()
    if len(w) <= n:
        return s
    cut = " ".join(w[:n])
    m = re.search(r"^(.*[,;:])\s", cut)
    if m and len(m.group(1).split()) >= n * 0.6:
        cut = m.group(1)
    return cut.rstrip(",;:") + "…"


def clauses(text: str) -> list[str]:
    parts = re.split(r";\s+|\.\s+|,\s+(?:and|but|while|whereas|so)\s+|\s+whereas\s+|\s+but\s+|:\s+", text)
    out = []
    for p in parts:
        p = p.strip(" .;,")
        if len(tokens(p)) >= 1 and len(p) >= 3:
            out.append(p)
    return out


def distinctive_phrases(clause: str, stem_toks: set[str], idf: dict[str, float], k: int = 3) -> list[str]:
    """Short phrases of the clause that carry the answer: content-word bigrams and the strongest single words."""
    words = re.findall(r"[A-Za-z][A-Za-z\-']+|[0-9]+(?:\.[0-9]+)?|[ऀ-ॣ०-ॿ]+", clause)
    toks = [(w, (tokens(w) or [""])[0]) for w in words]
    new = [(w, t) for w, t in toks if t and t not in stem_toks]
    scored = sorted(new, key=lambda x: -idf.get(x[1], 1.0))
    singles = []
    for w, t in scored:
        if w.lower() not in singles and len(w) >= 3:
            singles.append(w.lower())
        if len(singles) >= k:
            break
    bigrams = []
    for (w1, t1), (w2, t2) in zip(toks, toks[1:]):
        if t1 and t2 and (t1 not in stem_toks or t2 not in stem_toks):
            bigrams.append(f"{w1} {w2}".lower())
    return list(dict.fromkeys(bigrams[:2] + singles))


def key_point(clause: str, stem: str, stem_toks: set[str], idf: dict, weight: float, must: bool) -> dict:
    alias = distinctive_phrases(clause, stem_toks, idf)
    extra: list[str] = []
    for a in alias:
        extra += aliases_for(a)
        if " " not in a and a.isascii() and len(a) >= 6:
            extra += stt_variants(a)
    stem_l = stem.lower()
    alias = list(dict.fromkeys(alias + extra))
    if not alias:       # every word of the point is already in the question: the whole point is the phrase to hear
        alias = [re.sub(r"[^\w\s’'-]", "", clause.lower()).strip()] or [clause.lower()]
    alias_l = set(a.lower() for a in alias)
    wrong = [w for w in contradictions_for(clause) if w not in clause.lower() and w not in stem_l and w.lower() not in alias_l]
    return {"t": clause, "w": round(weight, 3), "must": must, "alias": alias, "wrong": wrong}


def key_points_from(text: str, stem: str, idf: dict, max_points: int = 3) -> list[dict]:
    stem_toks = set(tokens(stem))
    cands = [c for c in clauses(text) if len(set(tokens(c)) - stem_toks) >= 1]
    if not cands:
        cands = [text]
    cands = cands[:max_points]
    w = 1.0 / len(cands)
    return [key_point(c, stem, stem_toks, idf, w, must=(len(cands) == 1)) for c in cands]


# ---------------------------------------------------------------------------------------------

class ChapterCtx:
    def __init__(self, ch: Chapter, db: sqlite3.Connection, item_stems: list[str]):
        self.ch = ch
        record = load_raw(ch)
        self.hay = raw_haystack(ch, record).lower()
        sents = prose_sentences(ch, record)
        stem_toks = [set(tokens(s)) for s in item_stems]
        keep = []
        for s in sents:
            if s.text.rstrip().endswith("?"):
                continue
            st = set(tokens(s.text))
            if re.match(r"^\(?(?:[ivx]{1,4}|[a-h]|\d{1,2})[.)]\s", s.text) or re.match(r"^\d{1,2}\.\s", s.text):
                continue        # a numbered line: exercise or list debris, not teaching prose
            if st and any(len(st & q) / len(st) >= 0.7 for q in stem_toks if q):
                continue        # the question itself, printed in an exercise
            keep.append(s)
        self.sents = keep
        self.toks = [tokens(s.text) for s in keep]
        self.bm = BM25(self.toks) if keep else None
        self.idf = self.bm.idf if self.bm else {}
        self.chunks = ChunkIndex(chapter_chunks(db, ch))

    def top(self, q: list[str], k: int = 5) -> list[tuple[int, float]]:
        return self.bm.top(q, k) if self.bm else []

    def printed(self, text: str) -> bool:
        t = norm_ws(text).lower()
        return bool(t) and t in self.hay


def ground(ctx: ChapterCtx, it: dict, extra: str = "") -> tuple[list[int], list[float]]:
    q = tokens(it["stem"] + " " + extra)
    top = ctx.top(q, 5)
    return [i for i, _ in top], [s for _, s in top]


def support_fields(ctx: ChapterCtx, idx: list[int]) -> dict:
    texts = [ctx.sents[i].text for i in idx]
    sup = " ".join(texts)
    chunk = ctx.chunks.find(texts[0]) if texts else None
    return {"support": sup, "support_chunk": chunk, "concept": ctx.sents[idx[0]].heading if idx else ""}


def key_mcq_textbook(ctx: ChapterCtx, it: dict) -> dict | None:
    opts = it["options"]
    st = it["stem"].strip()
    if it["subject"] == "Mathematics" or re.match(r"^(find|explain|write|describe|discuss|give|state|define|name the following)\b", st, re.I) \
            or not (st.endswith("?") or st.endswith("____") or st.endswith(":") is False and re.search(r"\b(is|are|was|were|of|the|to|by|as|in|refer to|called)\s*[-–—:]?$", st)):
        return None
    if any(re.search(r"\b(all|none|both) of (the )?(above|these)|both \(?[a-d]\)? and", o, re.I) for o in opts):
        return None
    stem_q = tokens(it["stem"])
    cand = [i for i, _ in ctx.top(stem_q + [t for o in opts for t in tokens(o)], 12)]
    best = []
    for oi, o in enumerate(opts):
        ot = tokens(o)
        if not ot:
            return None
        sc, at = 0.0, None
        for i in cand:
            s = coverage(ot, ctx.toks[i]) * (0.4 + coverage(stem_q, ctx.toks[i]))
            if s > sc:
                sc, at = s, i
        best.append((sc, oi, at))
    best.sort(reverse=True)
    (s1, o1, at1), (s2, _, _) = best[0], best[1]
    if s1 < 0.7 or s1 - s2 < 0.3 or at1 is None or coverage(stem_q, ctx.toks[at1]) < 0.7:
        return None
    if NEGATIONS.search(it["stem"]) and re.search(r"\bnot\b|\bexcept\b", it["stem"], re.I):
        return None             # "which is NOT ..." needs reasoning: left to review
    return {"answer": {"index": o1}, **support_fields(ctx, [at1])}


def check_exemplar_mcq(ctx: ChapterCtx, it: dict) -> tuple[dict, list[str]]:
    opts = it["options"]
    k = it["answer"]["index"]
    stem_q = tokens(it["stem"])
    cand = [i for i, _ in ctx.top(stem_q + tokens(opts[k]), 12)]
    cov = []
    for o in opts:
        ot = tokens(o)
        cov.append(max((coverage(ot, ctx.toks[i]) * (0.4 + coverage(stem_q, ctx.toks[i])) for i in cand), default=0) if ot else 0)
    flags = []
    negq = bool(re.search(r"\bnot\b|\bincorrect\b|\bexcept\b|\bfalse\b", it["stem"], re.I))
    other = cov.index(max(cov))
    textual = lambda o: len(tokens(o)) >= 2 and not re.search(r"\d", o)
    if not negq and cov[k] < 0.15 and max(cov) >= 0.9 and textual(opts[other]) and textual(opts[k]):
        flags.append("key_conflict")    # the book clearly supports another option: the key (or its alignment) is doubtful
    sup_idx = cand[:1]
    best_for_key = max(cand, key=lambda i: coverage(tokens(opts[k]), ctx.toks[i]) + coverage(stem_q, ctx.toks[i]), default=None)
    if best_for_key is not None:
        sup_idx = [best_for_key]
    out = support_fields(ctx, sup_idx) if sup_idx else {"support": "", "support_chunk": None, "concept": ""}
    if sup_idx and coverage(tokens(opts[k]) + stem_q, ctx.toks[sup_idx[0]]) < 0.25:
        flags.append("support_weak")
    return out, flags


def key_fill(ctx: ChapterCtx, it: dict) -> dict | None:
    stem = it["stem"]
    if stem.count("____") != 1:
        return None
    choices = None
    m = re.search(r"\(([^()]*/[^()]*)\)\s*\.?$", stem)
    if m:
        choices = [c.strip() for c in m.group(1).split("/") if c.strip()]
        stem = stem[:m.start()].strip()
    left, _, right = stem.partition("____")
    lw = re.findall(r"[\w'’-]+", left.lower())[-5:]
    rw = re.findall(r"[\w'’-]+", right.lower())[:5]
    best = None
    for i in ctx.top(tokens(stem), 12):
        si = i[0]
        words = re.findall(r"[\w'’-]+", ctx.sents[si].text)
        low = [w.lower() for w in words]
        for start in range(len(low)):
            nl = 0
            while nl < len(lw) and start - 1 - nl >= 0 and low[start - 1 - nl] == lw[len(lw) - 1 - nl]:
                nl += 1
            for ln in range(1, 5):
                end = start + ln
                if end > len(low):
                    break
                nr = 0
                while nr < len(rw) and end + nr < len(low) and low[end + nr] == rw[nr]:
                    nr += 1
                ctxlen = nl + nr
                if ctxlen < 3 or (nl == 0 and len(lw) > 0 and nr < 3) or (nr == 0 and len(rw) > 0 and nl < 3):
                    continue
                if len(rw) and nr == 0 and len(lw) and nl < 4:
                    continue
                ans = " ".join(words[start:end])
                if choices and ans.lower() not in [c.lower() for c in choices]:
                    continue
                score = ctxlen - 0.3 * ln
                if not best or score > best[0]:
                    best = (score, ans, si)
    if not best or best[0] < 4.5 or it["language"] != "en" or not re.search(r"[A-Za-z]{3,}", best[1]) \
            or not tokens(best[1]):
        return None
    _, ans, si = best
    alias = [ans.lower()] + aliases_for(ans)
    core = re.sub(r"^(the|a|an)\s+", "", ans.lower())
    if core != ans.lower():
        alias.append(core)
    if " " in core:
        alias.append(core.split()[-1]) if len(core.split()[-1]) >= 5 else None
    return {"answer": {"blanks": [list(dict.fromkeys(alias))]}, **support_fields(ctx, [si])}


def key_tf(ctx: ChapterCtx, it: dict) -> dict | None:
    st = re.sub(r"^(?:state whether[^:—–-]*[:—–-]\s*)", "", it["stem"], flags=re.I)
    q = tokens(st)
    if len(q) < 3:
        return None
    for si, _ in ctx.top(q, 5):
        stoks = ctx.toks[si]
        cov = coverage(q, stoks)
        neg_s = bool(NEGATIONS.search(ctx.sents[si].text))
        neg_q = bool(NEGATIONS.search(st))
        swapped = any(a in stoks and w in q and a not in q for w in q for a in [x for x in contradictions_for(w)])
        if cov >= 0.85 and neg_s == neg_q and not swapped:
            return {"answer": {"value": True}, **support_fields(ctx, [si])}
        if cov >= 0.75 and (neg_s != neg_q or swapped):
            return {"answer": {"value": False}, **support_fields(ctx, [si])}
    return None


DEF_Q = re.compile(r"^(?:what (?:is|are|do you mean by|is meant by|do you understand by)(?: the term| an?| the)?|define(?: the term)?|"
                   r"what does the term)\s+(.+?)\s*[?.]?$", re.I)


def key_open(ctx: ChapterCtx, it: dict) -> dict | None:
    """Textbook open items get an automatic key only for definitions ("What is X?", "Define X."): the chapter's own
    "X is ..." / "... is called X" sentence. Everything else needs an authored key (tools/viva/authored)."""
    m = DEF_Q.match(it["stem"].strip())
    if not m or it["language"] != "en":
        return None
    term = re.sub(r"^(?:the|an?)\s+", "", m.group(1).strip(" ?.").lower())
    term = re.sub(r"\s+in\s+(?:a|an|the)?\s*\w+$", "", term) if len(term.split()) > 4 else term
    if not (1 <= len(term.split()) <= 5) or re.search(r"\b(and|or|between|difference)\b", term):
        return None
    pats = [re.compile(rf"^(?:the\s+|an?\s+)?{re.escape(term)}s?\s*(?:\([^)]*\)\s*)?(?:is|are)\s+(?:defined\s+as|known\s+as)\s+(.{{12,}})|"
                       rf"^(?:the\s+|an?\s+)?{re.escape(term)}s?\s*(?:\([^)]*\)\s*)?(?:refers to|means)\s+(.{{12,}})", re.I),
            re.compile(rf"(.{{12,}}?)\s+(?:is|are)\s+(?:called|known as|termed|defined as)\s+(?:the\s+|an?\s+)?{re.escape(term)}s?\b", re.I)]
    for i, sent in enumerate(ctx.sents):
        t = sent.text
        if len(t) > 300:
            continue
        for p in pats:
            mm = p.search(t)
            body = next((g for g in mm.groups() if g), "") if mm else ""
            if mm and len(tokens(body)) >= 4 and not re.match(r"(?:one of|a part of|a type of|a kind of|a short|an important)\b", body, re.I):
                ref = clip_words(t, 30)
                kps = key_points_from(body, it["stem"], ctx.idf, 2)
                return {"ref_answer": ref, "key_points": kps, **support_fields(ctx, [i])}
    return None


def key_open_unused(ctx: ChapterCtx, it: dict) -> dict | None:
    stem_q = tokens(it["stem"])
    top = ctx.top(stem_q, 5)
    if not top:
        return None
    i1, s1 = top[0]
    cov = coverage(stem_q, ctx.toks[i1])
    new = set(ctx.toks[i1]) - set(stem_q)
    margin = (s1 - top[1][1]) / s1 if len(top) > 1 and s1 else 1.0
    if cov < 0.5 or len(new) < 2 or (margin < 0.1 and cov < 0.7):
        return None
    idx = [i1]
    if len(top) > 1:
        i2, s2 = top[1]
        if abs(i2 - i1) == 1 and s2 >= 0.6 * s1 and it["type"] == "long":
            idx = sorted([i1, i2])
    text = " ".join(ctx.sents[i].text for i in idx)
    if len(text) > 420:
        return None
    ref = clip_words(text, 30)
    kps = key_points_from(text, it["stem"], ctx.idf, 4 if it["type"] == "long" else 3)
    return {"ref_answer": ref, "key_points": kps, **support_fields(ctx, idx)}


def difficulty(it: dict) -> int:
    base = {"tf": 1, "fill": 2, "mcq": 2, "match": 3, "short": 3, "long": 4, "numerical": 4}[it["type"]]
    if len(it["stem"]) > 160:
        base += 1
    if re.search(r"long answer", it.get("section", ""), re.I):
        base += 1
    if it["source"] == "intext":
        base -= 1
    return max(1, min(5, base))


def load_authored() -> dict[str, dict]:
    out = {}
    for f in sorted(AUTHORED.glob("*.json")):
        for row in json.loads(f.read_text(encoding="utf-8")):
            out[row["uid"]] = row
    return out


def main() -> int:
    chapters = {c.key: c for c in pack_chapters()}
    raw = [r for r in read_jsonl(WORK / "raw_items.jsonl")]
    ex = read_jsonl(WORK / "exemplar_items.jsonl")
    authored = load_authored()
    by_ch: dict[str, list[dict]] = defaultdict(list)
    for r in raw:
        if set(r["flags"]) & DROP and r["uid"] not in authored:
            continue
        by_ch[f"{r['code']}{r['chapter']:02d}"].append(r)
    for r in ex:
        by_ch[f"{r['code']}{r['chapter']:02d}"].append(r)
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    out: list[dict] = []
    stats: Counter = Counter()
    for n, (key, items) in enumerate(sorted(by_ch.items())):
        ch = chapters[key]
        ctx = ChapterCtx(ch, db, [i["stem"] for i in items if i["source"] != "exemplar"])
        for it in items:
            flags = [f for f in it["flags"] if f != "numeric_mcq"]
            res = None
            a = authored.get(it["uid"])
            typ = it["type"]
            if a:
                res = {k: v for k, v in a.items() if k not in ("uid", "note")}
                if "support" in res and not ctx.printed(res["support"]):
                    flags.append("needs_review")      # authored support must be verbatim in the chapter
                    stats["authored_support_not_found"] += 1
                if "support" in res and res.get("support_chunk") is None:
                    res["support_chunk"] = ctx.chunks.find(res["support"])
                res.setdefault("concept", "")
                # an authored key was checked against the chapter by hand: extraction heuristics no longer apply
                flags = [f for f in flags if f in ("figure", "activity")] + list(a.get("flags", []))
                if a.get("drop"):
                    flags.append("needs_review")
                key_src = "authored"
                typ = a.get("type", typ)
            elif it["source"] == "exemplar":
                key_src = "exemplar_official"
                if typ == "mcq":
                    sup, f2 = check_exemplar_mcq(ctx, it)
                    flags += f2
                    if "key_conflict" in f2:
                        flags.append("needs_review")
                    res = {"answer": it["answer"], **sup}
                else:
                    ans = it["official_answer"]
                    idx, _ = ground(ctx, it, ans)
                    sup = support_fields(ctx, idx[:1]) if idx else {"support": "", "support_chunk": None, "concept": ""}
                    if not idx or coverage(tokens(ans), tokens(sup["support"])) < 0.2:
                        flags.append("support_weak")
                    res = {"ref_answer": clip_words(ans, 30), "key_points": key_points_from(ans, it["stem"], ctx.idf,
                           4 if typ == "long" else 3), **sup}
            else:
                key_src = "textbook_extractive"
                if "numeric_mcq" in it["flags"]:
                    res = None
                elif typ == "mcq":
                    res = key_mcq_textbook(ctx, it)
                elif typ == "fill":
                    res = key_fill(ctx, it)
                elif typ == "tf":
                    res = None          # hand-check: automatic true/false keys were unreliable (antonym/negation); authored only
                elif typ in ("short", "long"):
                    res = key_open(ctx, it)
                elif typ == "match":
                    res = None          # textbook match keys: authored only (spec: every match is human-reviewed)
            if res is None:
                flags.append("needs_review")
                stats[f"nokey_{it['source']}_{typ}"] += 1
                res = {}
            # verifier (§3.4 stage 4)
            if it["source"] != "exemplar":
                pieces = it.get("pieces") or [it["stem"]]
                if not all(ctx.printed(p) for p in pieces if len(p) > 3):
                    flags.append("needs_review")
                    stats["stem_not_in_raw"] += 1
            sup = res.get("support", "")
            if not sup:
                flags.append("needs_review")
                stats["no_support"] += 1
            elif not ctx.printed(sup):
                # sentences were rebuilt from lines (de-hyphenation): accept when every sentence's first 60 chars are printed
                if not all(ctx.printed(s[:60]) for s in re.split(r"(?<=[.?!।])\s+", sup) if len(s) > 20):
                    flags.append("needs_review")
                    stats["support_not_verbatim"] += 1
            if typ in ("short", "long") and res.get("ref_answer"):
                nums_ref = set(re.findall(r"\d+(?:\.\d+)?", res["ref_answer"]))
                nums_ok = set(re.findall(r"\d+(?:\.\d+)?", sup + " " + it["stem"] + " " + (it.get("official_answer") or "")))
                if nums_ref - nums_ok:
                    flags.append("needs_review")
                    stats["ref_number_unsupported"] += 1
                for kp in res.get("key_points", []):
                    if not (set(tokens(kp["t"])) & set(tokens(sup + " " + (it.get("official_answer") or "")))) and key_src != "authored":
                        flags.append("needs_review")
                        stats["keypoint_unsupported"] += 1
                        break
            if typ == "mcq" and res.get("answer") and not (0 <= res["answer"]["index"] < len(it["options"])):
                flags.append("needs_review")
            row = {**{k: v for k, v in it.items() if k not in ("raw_options", "pieces", "parent", "line", "flags")},
                   "type": typ, "options": it.get("options") or [], "pairs": res.get("pairs"),
                   "answer": res.get("answer"), "ref_answer": res.get("ref_answer"), "key_points": res.get("key_points"),
                   "support": sup, "support_chunk": res.get("support_chunk"), "concept": res.get("concept") or "",
                   "key_source": key_src, "flags": sorted(set(flags)), "review": "auto"}
            for fld in ("stem", "stem_spoken", "options", "options_spoken"):
                if a and fld in a:
                    row[fld] = a[fld]
            row["difficulty"] = difficulty(row)
            out.append(row)
            stats["shippable" if not set(row["flags"]) & SHIP_BLOCK else "held"] += 1
        if n % 100 == 0:
            print(f"  {n}/{len(by_ch)} {key}", flush=True)
    write_jsonl(WORK / "items.keyed.jsonl", out)
    ship = [r for r in out if not set(r["flags"]) & SHIP_BLOCK]
    print(f"keyed {len(out)} items; shippable {len(ship)}; by type {Counter(r['type'] for r in ship)}; "
          f"by source {Counter(r['key_source'] for r in ship)}")
    print(dict(stats))
    return 0


if __name__ == "__main__":
    sys.exit(main())
