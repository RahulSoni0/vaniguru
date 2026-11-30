"""Stage 1 (VIVA_SPEC §3.1-§3.3): extract NCERT textbook exercise and in-text items from the raw page text.

Rules only, no model. Reads ~/vaniguru-models/ncert/text/<code>/<code><NN>.json for the 1,024 pack chapters.
Output: ~/vaniguru-models/ncert/build/raw_items.jsonl, one item per line, with flags explaining any drop.
"""
from __future__ import annotations

import re
import sys
from collections import Counter

from common import (Chapter, LEGACY_HINDI, WORK, norm_ws, pack_chapters, raw_lines, repair_hindi, spoken,
                    write_jsonl, RawLine)


def hnorm(s: str) -> str:
    return re.sub(r"[\s,'’?!:.\-–—]+", " ", s.lower()).strip()


END_HEADS = {
    "exercises", "exercise", "end of chapter exercises", "end-of-chapter exercises", "questions and activities",
    "questions activities and projects", "review questions", "let us enhance our learning", "keep the curiosity alive",
    "short answer questions", "long answer questions", "very short answer type", "very short answer questions",
    "short answer type", "long answer type", "short answer type questions", "long answer type questions",
    "numerical questions", "test your understanding", "answer in brief", "answer in a short essay",
    "answer the following questions in about 30 words", "answer the following questions in about 120 words",
    "thinking about the text", "understanding the text", "understanding the poem", "reading with insight",
    "talking about the text", "thinking about the poem", "thinking about language", "questions for practice",
    "multiple choice questions", "objective type questions", "short answers", "long answers", "let us reflect",
    "revise reflect refine", "check your understanding", "exercises and projects", "think it out", "let us discuss",
    "पाठ से", "मेरी समझ से", "मिलकर करें मिलान", "सोच विचार के लिए", "प्रश्न अभ्यास", "अभ्यास", "प्रश्नावली",
    "पुनरवलोकन प्रश्न", "पुनरावलोकन प्रश्न", "अभ्यास प्रश्न", "प्रश्न और अभ्यास", "पाठ के आस पास", "बोध प्रश्न",
}
IN_HEADS = {
    "questions", "intext questions", "intext question", "pause and ponder", "figure it out", "think and reflect",
    "let s recall", "lets recall", "let us recall", "let s discuss", "think about it", "stop and think",
    "check your progress", "oral comprehension check", "comprehension check", "think and answer", "quick check",
    "check your learning", "test yourself",
}
STOP_HEADS = re.compile(
    r"^(what you have learnt|summary|activity|suggested readings?|project|projects|glossary|keywords?|key words|points to ponder|"
    r"example|solution|notes?|references?|annexure|let us do|do you know|more to know|appendix|answers?|working notes|"
    r"procedure|extended learning|group activity|things to do|try this|पढ़ने के लिए|खोजबीन के लिए|झरोखे से|साझी समझ|"
    r"शब्द संपदा|आज की पहेली|गतिविधि)\b", re.I)

ITEM = re.compile(r"^(?:Q\.?\s*)?(\d{1,2}|[१-९][०-९]?)\s*[.)](?!\d)\s*(.*)$|^\((\d{1,2})\)\s*(.*)$")
DEC_ITEM = re.compile(r"^(\d{1,2}\.\d{1,2})\s+(.*)$")
ROMAN = re.compile(r"^\(?([ivx]{1,5})\)\s*(.*)$")
LETTER_SUB = re.compile(r"^\(([e-h])\)\s*(.*)$")
HITEM = re.compile(r"^\(([कखगघङचछजझ])\)\s*(.*)$")
OPT = re.compile(r"^(?:\(([a-dA-D])\)|([a-d])\)|([A-D])[.)]|([a-d])\.)\s*(.+)$")
BOXOPT = re.compile(r"^[-□☐❑▢]\s*(.+)$")
INLINE_OPTS = re.compile(r"\(([a-d])\)\s*(.+?)(?=\s*\([a-d]\)|$)")
GROUP = re.compile(r"(answer the following|following questions|multiple choice|choose the correct|fill in the blanks?|"
                   r"true or false|state whether|match the|give reasons?|define the following|write short notes|"
                   r"explain the following|answer in|in about \d+ words|give one example|give two examples|"
                   r"name the following|निम्नलिखित|उत्तर दीजिए|रिक्त स्थान)", re.I)

FIG = re.compile(r"\b(fig\.?|figure|diagram|shown (?:below|above|here|in)|given (?:below|above|alongside)|graph|plot|map|"
                 r"picture|photograph|image|sketch|draw|label the|labelled|table|chart|cartoon|illustration)\b|चित्र|तालिका", re.I)
ACT = re.compile(r"\b(collect|visit|survey|interview|discuss (?:with|in)|in groups?|your (?:teacher|friends?|family|parents|"
                 r"classmates|school|locality|area|neighbourhood|village|town|city|state|home|house|elders)|project|"
                 r"make a (?:model|list|poster|chart)|prepare a|find out|observe|activity|write an? (?:essay|letter|story|poem|"
                 r"paragraph|report|diary)|role play|debate|your own|imagine|do you think|what do you feel|in your opinion|"
                 r"your experience|you feel|would you|have you ever|if you were|according to you|in your view|do you agree|"
                 r"your life|around you|share with|recite|act out|look up|dictionary|newspaper)\b|"
                 r"समूह|चर्चा|अपने (?:मित्र|परिवार|शिक्षक|साथि)|अपनी लेखन|आपके|आपको|आपकी|आप |कल्पना|अपने आस-पास|कक्षा में", re.I)
REFS = re.compile(r"\b(question|questions)\s*\d|\b(above|previous) question|the question above|in q\.?\s*\d", re.I)
PROOF = re.compile(r"\b(show that|prove|construct|derive|verify that|in how many (?:different )?ways|different ways)\b", re.I)
NUMQ = re.compile(r"\b(calculate|compute|find the (?:value|number|area|length|ratio|speed|mass|current|resistance|sum|"
                  r"product|perimeter|volume|time|distance|cost|amount|probability|mean|median|mode)|how (?:much|many)|"
                  r"evaluate|solve|simplify|determine the|work out)\b", re.I)
Q_START = re.compile(r"^(what|why|how|which|who|whom|when|where|name|define|state|list|give|explain|describe|distinguish|"
                     r"differentiate|compare|write|mention|identify|discuss|what's|is|are|does|do|can|did|was|were|will|"
                     r"would|should|in what|on what|enumerate|briefly|justify|suggest|elaborate|classify|distinguish|"
                     r"illustrate|outline|examine|account for|comment|summarise|summarize|trace|highlight|point out)\b", re.I)
HQ = re.compile(r"(क्या|क्यों|कैसे|कौन|किस|कहाँ|कब|कितन|बताइए|लिखिए|समझाइए|स्पष्ट|कीजिए|दीजिए)")
LONGQ = re.compile(r"\b(explain|describe|discuss|elaborate|in detail|essay|distinguish|differentiate|compare|100|150|"
                   r"justify|critically|examine|analy[sz]e|account for)\b|विस्तार|वर्णन", re.I)


NUMUNIT = re.compile(r"\d+(?:\.\d+)?\s*(?:Ω|V|W|A|mA|kW|kWh|J|kJ|N|kg|g|mg|m|cm|mm|km|s|h|hr|hours?|minutes?|min|°C|K|Hz|"
                     r"mol|L|mL|%|D|Rs\.?|₹)(?![A-Za-z])")


def is_numeric(stem: str) -> bool:
    return len(NUMUNIT.findall(stem)) >= 2


def classify(stem: str, opts: list[str], ctx: str, subject: str) -> str:
    s = stem.lower()
    c = ctx.lower()
    if re.search(r"\bmatch\b|column|मिलान|मिलाइए|जोड़ी", s + " " + c):
        return "match"
    if len(opts) >= 3:
        return "mcq"
    if "____" in stem or re.search(r"fill in the blank|रिक्त", s + " " + c):
        return "fill"
    if re.search(r"true or false|true/false|state whether|\bt/f\b|सही या गलत|सत्य|असत्य", s + " " + c):
        return "tf"
    if subject == "Mathematics" or NUMQ.search(stem) or is_numeric(stem):
        return "numerical"
    if LONGQ.search(s) or len(stem) > 220 or re.search(r"150 words|essay|long answer", c):
        return "long"
    return "short"


def sections(L: list[RawLine]) -> list[tuple[str, str, int, int]]:
    heads = []
    n = len(L)
    for k, rl in enumerate(L):
        l = rl.text
        h = hnorm(l)
        ws = h.split()
        if len(ws) >= 2 and len(set(ws)) == 1 and ws[0] in ("exercises", "exercise", "questions"):
            h = ws[0]
        if len(l) > 60:
            continue
        if h in END_HEADS or (h.startswith("exercise") and len(h) < 16) or re.fullmatch(r"exercise \d{1,2}(?: \d{1,2})?", h):
            heads.append((k, "exercise", l))
        elif h in IN_HEADS or re.fullmatch(r"intext questions?", h):
            heads.append((k, "intext", l))
        elif STOP_HEADS.match(l.strip()):
            heads.append((k, "stop", l))
    has_ex = any(kind == "exercise" and not hnorm(h).startswith("questions") for _, kind, h in heads)
    out = []
    for i, (k, kind, h) in enumerate(heads):
        if kind == "stop":
            continue
        end = heads[i + 1][0] if i + 1 < len(heads) else n
        if hnorm(h) == "questions":
            kind = "exercise" if (k > 0.8 * n and not has_ex) else "intext"
        if kind == "intext":
            end = min(end, k + 60)
        out.append((kind, h, k + 1, end))
    last_end = max([a for kind, h, a, b in out if kind == "exercise"], default=-1)
    start = int(0.75 * n)
    if last_end < start:
        run = [k for k in range(start, n) if ITEM.match(L[k].text)]
        qs = sum(1 for k in range(start, n) if L[k].text.rstrip().endswith("?"))
        if len(run) >= 3 and qs >= 3:
            out.append(("exercise", "(unlabelled end block)", run[0], n))
    return out


def parse_items(L: list[RawLine], kind: str, head: str, a: int, b: int) -> list[dict]:
    res: list[dict] = []
    cur: dict | None = None
    group: str | None = None

    def close():
        nonlocal cur
        if cur and (cur["stem"].strip() or cur["opts"]):
            res.append(cur)
        cur = None

    def new(n, stem, k, parent):
        return {"number": n, "stem": stem or "", "opts": [], "line": k, "page": L[k].page, "section": head,
                "source": kind, "parent": parent, "pieces": [stem or ""]}

    for k in range(a, b):
        l = L[k].text
        if kind == "intext" and re.match(r"^\d{1,2}\.\d{1,2}\s+[A-Z][A-Z ]{3,}", l):
            break
        dm = DEC_ITEM.match(l) if kind == "exercise" else None
        if dm and not re.match(r"^[A-Z][A-Z ]{4,}$", dm.group(2) or ""):
            close(); group = None
            cur = new(dm.group(1), dm.group(2), k, None)
            continue
        o = OPT.match(l)
        bo = BOXOPT.match(l)
        if cur is not None and o and not (o.group(4) and len(cur["opts"]) == 0 and not cur["stem"]):
            letter = (o.group(1) or o.group(2) or o.group(3) or o.group(4)).lower()
            # an "(a)"-lettered sub-question (long, ends with ?) after a group instruction is a sub-item, not an option
            body = o.group(5).strip()
            if (cur.get("is_group") or GROUP.search(cur["stem"])) and (body.endswith("?") or len(body) > 90) and letter == "a" and not cur["opts"]:
                group = cur["stem"]
                cur["is_group"] = True
                close()
                cur = new(f"{len(res)}({letter})", body, k, group)
                cur["sub"] = True
                continue
            if cur.get("sub") and (body.endswith("?") or len(body) > 90):
                parent = cur["parent"]
                close()
                cur = new(f"({letter})", body, k, parent)
                cur["sub"] = True
                continue
            cur["opts"].append([letter, body])
            continue
        if cur is not None and bo:
            cur["opts"].append([chr(97 + len(cur["opts"])), bo.group(1).strip()])
            continue
        m = ITEM.match(l)
        h = HITEM.match(l)
        if m or h:
            close(); group = None
            if m:
                n = m.group(1) or m.group(3)
                stem = m.group(2) if m.group(1) else m.group(4)
            else:
                n, stem = h.group(1), h.group(2)
            cur = new(n, stem, k, None)
            continue
        r = ROMAN.match(l)
        if r and cur is not None:
            body = (r.group(2) or "").strip()
            looks_option = (cur["stem"] and not cur.get("sub") and not GROUP.search(cur["stem"]) and len(body) < 60
                            and not body.endswith("?"))
            if looks_option:
                cur["opts"].append([chr(97 + len(cur["opts"])), body])
                continue
            if not cur.get("sub"):
                group = cur["stem"]
                cur["is_group"] = True
                parent_no = cur["number"]
                close()
            else:
                parent_no = cur["number"].split("(")[0]
                close()
            cur = new(f"{parent_no}({r.group(1)})", body, k, group)
            cur["sub"] = True
            continue
        if cur is not None:
            if cur["opts"]:
                cur["opts"][-1][1] += " " + l
            else:
                if kind == "intext" and cur["stem"].rstrip().endswith("?") and len(l) > 70 and not l.endswith("?"):
                    close()
                    break
                cur["stem"] += (" " if cur["stem"] else "") + l
                cur["pieces"][-1] += (" " if cur["pieces"][-1] else "") + l
    close()
    return res


def finish(it: dict, ch: Chapter) -> dict | None:
    if it.get("is_group"):
        return None
    stem = norm_ws(re.sub(r"\[\s*\]|\(\s{0,2}\)\s*$", " ", it["stem"]))
    opts = it["opts"]
    # inline options printed on the stem line: "... is (a) x (b) y (c) z (d) w"
    if not opts and re.search(r"\(a\).+\(b\).+\(c\)", stem):
        head, _, tail = stem.partition("(a)")
        found = INLINE_OPTS.findall("(a)" + tail)
        if len(found) >= 3:
            stem = head.strip()
            opts = [[l, t.strip()] for l, t in found]
    # options sorted by printed letter (two-column layouts are read row by row)
    opts = sorted(opts, key=lambda o: o[0])
    letters = [o[0] for o in opts]
    option_texts = [norm_ws(o[1]) for o in opts]
    flags: list[str] = []
    if opts and letters != [chr(97 + i) for i in range(len(letters))]:
        flags.append("needs_review")          # missing / duplicated option letter
    parent = it.get("parent")
    ctx = (parent or "") + " " + it["section"]
    typ = classify(stem, option_texts, ctx, ch.subject)
    # Fill: a stem that ends in a bare "." or has "____"
    if typ == "fill" and "____" not in stem:
        if re.search(r"\s\.$", stem) or stem.endswith(" ."):
            stem = re.sub(r"\s*\.$", " ____.", stem)
        elif re.search(r"\b(is|are|called|of|the|a|an|by|as|to|in)\s*$", stem):
            stem = stem + " ____."
        else:
            flags.append("needs_review")
    # fragment: a sub-item that is not a question on its own gets its group instruction joined in
    joined = stem
    if parent and typ in ("short", "long", "numerical") and not (Q_START.match(stem) or stem.endswith("?") or HQ.search(stem)):
        if GROUP.search(parent) and len(parent) <= 140:
            joined = norm_ws(parent.rstrip(":") + ": " + stem)
        else:
            flags.append("fragment")
    if parent and typ in ("fill", "tf", "mcq") and len(stem) < 15:
        flags.append("fragment")
    text_all = joined + " " + " ".join(option_texts)
    if FIG.search(text_all):
        flags.append("figure")
    if ACT.search(joined):
        flags.append("activity")
    if re.match(r"^(?:true|false)\b[.,:]", joined, re.I):
        flags.append("not_question")      # a printed answer ("False. The other pair ..."), not a question
    if REFS.search(joined):
        flags.append("refers")
    if PROOF.search(joined):
        flags.append("proof")
    if typ == "numerical":
        flags.append("numerical")
    words = re.findall(r"[A-Za-zऀ-ॿ]{3,}", joined)
    if len(joined) > 300 or (len(words) < (2 if Q_START.match(joined) else 3) and typ != "mcq"):
        flags.append("length")
    if re.search(r"\b(table|data)\b", joined, re.I) or sum(c.isdigit() for c in joined) > 0.25 * max(1, len(joined)):
        flags.append("table")
    if ch.language == "hi":
        if LEGACY_HINDI.search(text_all):
            flags.append("legacy_font")
        joined, ok = repair_hindi(joined)
        option_texts = [repair_hindi(o)[0] for o in option_texts]
        if not ok:
            flags.append("needs_review")
    if typ == "mcq" and (is_numeric(joined + " " + " ".join(option_texts)) or all(re.fullmatch(r"[\d\s:/.,–-]+(?:\s*[A-Za-zΩ]{1,3})?", o) for o in option_texts)):
        flags.append("numeric_mcq")
    if typ == "mcq":
        if not (3 <= len(option_texts) <= 5) or any(len(o) > 120 or len(o) == 0 for o in option_texts):
            flags.append("bad_options")
        if re.search(r"(distinguish|write the|suggest|following pairs|calculate|consistent|give reasons)", joined, re.I):
            flags.append("bad_options")
    elif typ in ("short", "long") and not (Q_START.match(joined) or joined.rstrip().endswith("?") or HQ.search(joined)
                                            or GROUP.search(joined[:60])):
        flags.append("not_question")
    # options that look like a list of sub-questions
    if option_texts and sum(o.endswith("?") for o in option_texts) >= 2:
        flags.append("bad_options")
    sp, unsafe = spoken(joined, ch.subject)
    if unsafe or any(spoken(o, ch.subject)[1] for o in option_texts):
        flags.append("math_unsafe")
    return {
        "code": ch.code, "chapter": ch.chapter, "grade": ch.grade, "subject": ch.subject, "book": ch.book,
        "language": ch.language, "source": it["source"], "section": norm_ws(it["section"]), "number": str(it["number"]),
        "page": it["page"], "type": typ, "stem": joined, "stem_spoken": sp, "options": option_texts if typ == "mcq" else [],
        "raw_options": option_texts, "parent": parent, "pieces": [norm_ws(p) for p in it["pieces"] if p.strip()] + ([norm_ws(parent)] if parent else []),
        "flags": sorted(set(flags)),
    }


def explode(it: dict) -> list[dict]:
    """'Explain the following. (a) Why ...? (b) Why ...?' read as options -> one sub-item per question."""
    opts = it["opts"]
    if len(opts) < 2 or sum(o[1].rstrip().endswith("?") for o in opts) < max(2, len(opts) // 2):
        return [it]
    pieces: list[tuple[str, str]] = []
    for letter, body in sorted(opts):
        parts = re.split(r"\s*\(([e-h])\)\s*", body)
        pieces.append((letter, parts[0]))
        for i in range(1, len(parts) - 1, 2):
            pieces.append((parts[i], parts[i + 1]))
    out = []
    for letter, body in pieces:
        out.append({**it, "number": f"{it['number']}({letter})", "stem": body, "opts": [], "parent": it["stem"],
                    "pieces": [body], "sub": True})
    return out


def chapter_items(ch: Chapter) -> list[dict]:
    L = raw_lines(ch)
    out: list[dict] = []
    for kind, head, a, b in sections(L):
        for it in [x for y in parse_items(L, kind, head, a, b) for x in explode(y)]:
            f = finish(it, ch)
            if f:
                f["line"] = it["line"]
                out.append(f)
    seen, ded = set(), []
    for it in out:
        k = it["stem"][:80].lower()
        if k in seen:
            continue
        seen.add(k)
        ded.append(it)
    return ded


DROP = {"figure", "activity", "refers", "proof", "numerical", "length", "table", "legacy_font", "bad_options",
        "fragment", "not_question", "math_unsafe", "needs_review"}


def main(argv: list[str]) -> int:
    only = set(argv[1:])
    chapters = [c for c in pack_chapters() if not only or c.code in only or c.key in only]
    rows = []
    for i, ch in enumerate(chapters):
        its = chapter_items(ch)
        for j, it in enumerate(its):
            it["uid"] = f"{ch.key}-t{j:03d}"
        rows.extend(its)
        if i % 100 == 0:
            print(f"  {i}/{len(chapters)} {ch.key} items={len(its)}", flush=True)
    n = write_jsonl(WORK / "raw_items.jsonl", rows)
    usable = [r for r in rows if not (set(r["flags"]) & DROP)]
    print(f"raw_items: {n} items, {len(usable)} clean; types {Counter(r['type'] for r in usable)}")
    print("flags:", Counter(f for r in rows for f in r["flags"]).most_common())
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
