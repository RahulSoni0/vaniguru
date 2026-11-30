"""Guided-lesson plans per chapter (docs/LESSON_SPEC.md §4, owner decisions 4-5). Mac only, standard library.

Stages: book headings (numbered, else unnumbered, else even split) -> chunk mapping -> sizing (3-12 parts, 3,000-4,500
chars each, the "What you have learnt" box kept out of the parts and used for the closing line) -> key points and digest
spans (verbatim sentences from the part's chunks, caption debris and broken equations skipped) -> scripts -> check groups.

Scripts: hand-authored scripts in tools/lesson/authored/*.json are used where present (English + Hinglish, Hindi for
Hindi-medium books). Elsewhere script_en (English books) / script_hi (Hindi books) is an *extractive* reading script built
only from the part's own sentences (script_src='extractive'), and script_hinglish is left NULL for on-device generation
(LESSON_SPEC §4.4: languages without a script are generated on the phone from the digest + key points).

Output: ~/vaniguru-models/ncert/build/lesson_plans.jsonl (one row per part) and build/lesson_chapters.jsonl
"""
from __future__ import annotations

import json
import math
import re
import sqlite3
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "viva"))
from common import (PACK, TOOLS, WORK, Chapter, chapter_chunks, nb, norm_ws, pack_chapters, raw_lines, repair_hindi,  # noqa: E402
                    tokens, write_jsonl)

AUTHORED = TOOLS / "lesson" / "authored"
PART_TARGET = 3800
MERGE_BELOW = 2000
SPLIT_ABOVE = 6000
DIGEST_MAX = 2200
WPM = 130

STOP_SECTION = re.compile(r"^(?:exercises?|questions?|what you have learnt|summary|keywords?|key words|activity|example|"
                          r"solution|table|fig(?:ure)?|let us|let's|do you know|think|try|project|suggested|glossary|answers?|"
                          r"points to ponder|more to know|reprint|figure it out|pause and ponder|keep the curiosity|"
                          r"let us enhance|पाठ से|अभ्यास|प्रश्न|शब्द|मेरी समझ)", re.I)
EXERCISE_HEAD = re.compile(r"^(?:exercises?|let us enhance our learning|keep the curiosity alive|questions and activities|"
                           r"thinking about the (?:text|poem)|पाठ से|मेरी समझ से|मिलकर करें मिलान|पंक्तियों पर चर्चा|सोच-विचार के लिए|"
                           r"शब्दों की बात|आज की पहेली|खोजबीन के लिए|प्रश्न-अभ्यास|अभ्यास)\b", re.I)
SUMMARY_HEAD = re.compile(r"^(?:what you have learnt|summary|points to ponder|snapshots|in a nutshell|key points)\b", re.I)
DEBRIS = re.compile(r"\b(?:fig\.?|figure|activity|table|eq\.|equation)\s*\(?\d|\bIn In\b|\b(?:see|refer)\s+fig|^\(?[a-z]\)\s|"
                    r"\bactivity\b|_{2,}", re.I)


def heading_candidates(ch: Chapter) -> list[tuple[int, str, str, str]]:
    """[(line index, number or '', title, following text)] in book order."""
    L = raw_lines(ch)
    texts = [l.text for l in L]
    out = []
    numbered = re.compile(rf"^{ch.chapter}\.(\d{{1,2}})\s+(\S.{{0,70}})$")
    seq: list[tuple[int, str, str, str]] = []
    last = 0
    i = 0
    while i < len(texts):
        t = texts[i]
        m = numbered.match(t)
        if not (m and not t.rstrip().endswith((".", ",", "?")) and len(t.split()) <= 12 and not re.search(r"\d\s*[=×]", t)
                and int(m.group(1)) > last and (re.search(r"[A-Z]{2}", m.group(2)) or nb._is_title_cased(m.group(2)))):
            i += 1
            continue
        n = int(m.group(1))
        # over-printed, truncated display headings: "11.5 FA" x4, "11.5 FACTORS ON WHICH THE RESIST", "CTORS ... OF A", ...
        j = i
        frags: list[str] = []
        if re.search(r"[a-z]", t):
            frags.append(m.group(2).strip())
            j = i + 1
        while j < len(texts) and not re.search(r"[a-z]", texts[j]) and len(texts[j]) <= 80:
            frag = re.sub(rf"^{ch.chapter}\.{n}\s*", "", texts[j]).strip()
            if frag and frag not in frags:
                frags.append(frag)
            j += 1
        title = ""
        for f in frags:
            if not title:
                title = f
                continue
            if f in title:
                continue
            if title in f:
                title = f
                continue
            ov = next((k for k in range(min(len(title), len(f)), 2, -1) if title.endswith(f[:k])), 0)
            if ov:
                title = title + f[ov:]
            elif any(title.endswith(f[:k]) for k in range(1, 3)) is False:
                title = title + " " + f
        fol = " ".join(texts[j:j + 14])
        seq.append((i, f"{ch.chapter}.{n}", clean_title(title or m.group(2)), fol))
        last = n
        i = max(j, i + 1)
    if len(seq) >= 2:
        return seq
    # unnumbered headings: a short title-cased line followed by prose
    for i, t in enumerate(texts):
        if i + 1 >= len(texts):
            break
        nxt = texts[i + 1]
        if (3 <= len(t) <= 60 and len(t.split()) <= 8 and nb.is_heading_like(t, nxt) and nb._is_title_cased(t)
                and not STOP_SECTION.match(t) and len(nxt) >= 40 and not re.match(r"^[\d(]", t)
                and not t.isupper() or (ch.language == "hi" and 3 <= len(t) <= 40 and len(t.split()) <= 6 and len(nxt) >= 50
                                        and not t.endswith(("।", ".", ",", "?")) and not STOP_SECTION.match(t))):
            if re.search(r"\d{3,}|[=×,]", t) or nb.line_key(t) == nb.line_key(ch.title) or \
                    re.match(r"^(?:for example|however|but|so|thus|then|now|here|this|these|in this|such)\b", t, re.I):
                continue
            out.append((i, "", clean_title(t), following(texts, i)))
    return out


def clean_title(t: str) -> str:
    t = re.sub(r"\s+", " ", t).strip(" :-–—")
    if t.isupper() and re.search(r"[A-Z]", t):
        small = {"a", "an", "and", "as", "at", "by", "for", "in", "of", "on", "or", "the", "to", "with"}
        words = t.lower().split()
        t = " ".join(w if (i and w in small) else w[:1].upper() + w[1:] for i, w in enumerate(words))
        t = re.sub(r"\bOhm’S\b|\bOhm'S\b", "Ohm's", t)
    return t


def following(texts: list[str], i: int) -> str:
    return " ".join(texts[i + 1:i + 4])


def find_chunk(chunks: list[tuple[int, str]], probe_text: str, start_id: int) -> int | None:
    words = re.findall(r"\w+", probe_text.lower())
    for n in (8, 6):
        if len(words) < n:
            continue
        for off in range(0, min(len(words) - n + 1, 90), 3):
            probe = words[off:off + n]
            if len(probe) < n:
                continue
            pat = re.compile(r"\W+".join(map(re.escape, probe)))
            for cid, text in chunks:
                if cid >= start_id and pat.search(text.lower()):
                    return cid
    return None


def sentences_of(text: str) -> list[tuple[int, int, str]]:
    out = []
    pos = 0
    for para in text.split("\n"):
        for s in nb.split_sentences(para):
            i = text.find(s, pos)
            if i < 0:
                i = text.find(s)
            if i >= 0:
                out.append((i, i + len(s), s))
                pos = i + len(s)
    return out


IMPERATIVE = re.compile(r"^(?:calculate|compute|find|draw|note|plot|take|replace|plug|join|complete|change|let|suppose|observe|"
                        r"repeat|connect|measure|repeat|try|think|discuss|write|answer|name|list|explain|describe|"
                        r"collect|look|see|read|make|put|keep|remove|record|now|again|similarly|also|activity|example|redraw|determine|give|state|show)\b", re.I)


def good_sentence(s: str, language: str) -> bool:
    if not (40 <= len(s) <= 320) or "?" in s or DEBRIS.search(s) or IMPERATIVE.match(s.strip("“”\"' ")):
        return False
    if re.search(r"\b(?:example|activity|exercise)\s+\d", s, re.I) or re.search(r"\b[A-Z]{3,}(?:\s+[A-Z]{2,}){2,}", s):
        return False
    words = re.findall(r"[A-Za-z][a-z]+", s)
    if language == "en" and words and sum(w[0].isupper() for w in words[1:]) / max(1, len(words) - 1) > 0.35:
        return False            # caption / label debris: "Electric bulb or A resistor of resistance R Variable resistance"
    if sum(c.isdigit() for c in s) > 0.12 * len(s) or s.count("=") >= 1 or re.search(r"\(\d+\.\d+\)", s):
        return False
    first = next((c for c in s if c.isalpha()), "")
    if first and first.islower():
        return False
    share = nb.stop_word_share(s)
    return share >= (0.12 if language == "hi" else 0.25)


def plan_chapter(ch: Chapter, db: sqlite3.Connection) -> tuple[list[dict], dict]:
    chunks = chapter_chunks(db, ch)
    ids = [cid for cid, _ in chunks]
    size = {cid: len(t) for cid, t in chunks}
    heads = heading_candidates(ch)
    # summary box ("What you have learnt") -> excluded from parts, used for the closing line
    L = raw_lines(ch)
    summary_line, summary_chunk = "", None
    for i, rl in enumerate(L):
        if SUMMARY_HEAD.match(rl.text) and len(rl.text) < 40:
            fol = " ".join(x.text for x in L[i + 1:i + 6])
            fol = re.sub(r"^[n•\-\s]+", "", fol)
            summary_chunk = find_chunk(chunks, fol, ids[0])
            first = re.split(r"(?<=[.।])\s+(?:n\s+)?", fol)[0]
            summary_line = " ".join(first.split()[:20])
            break
    teach_end = ids[-1]
    if summary_chunk and summary_chunk > ids[0] + 1:
        teach_end = summary_chunk - 1 if summary_chunk - 1 >= ids[0] else ids[-1]
    for i, rl in enumerate(L[5:], start=5):
        if EXERCISE_HEAD.match(rl.text.strip()) and len(rl.text) < 45:
            cid = find_chunk(chunks, " ".join(x.text for x in L[i + 1:i + 5]), ids[0])
            if cid and ids[0] < cid <= teach_end and (i > 0.4 * len(L) or ch.language == "hi"):
                teach_end = cid - 1
                break
    # map headings to chunks, keep increasing
    mapped: list[tuple[int, str, str]] = []
    last = ids[0] - 1
    for _, num, title, fol in heads:
        cid = find_chunk(chunks, fol, last + 1) if fol else None
        if cid is None or cid <= last or cid > teach_end:
            continue
        mapped.append((cid, num, title))
        last = cid
    numbered = bool(mapped) and all(m[1] for m in mapped)
    # sections
    starts = [m[0] for m in mapped]
    secs = []
    if not starts or starts[0] != ids[0]:
        secs.append({"first": ids[0], "titles": [ch.title], "nums": [""], "src": "intro"})
    for j, (cid, num, title) in enumerate(mapped):
        secs.append({"first": cid, "titles": [title], "nums": [num], "src": "heading"})
    for j, s in enumerate(secs):
        s["last"] = (secs[j + 1]["first"] - 1) if j + 1 < len(secs) else teach_end
    secs = [s for s in secs if s["last"] >= s["first"]]
    chars = lambda s: sum(size[c] for c in range(s["first"], s["last"] + 1) if c in size)
    total = sum(size[c] for c in ids if c <= teach_end)
    target_n = max(3, min(12, round(total / PART_TARGET)))
    if total < 10500:
        target_n = 3
    # split very large sections at chunk boundaries
    out = []
    for s in secs:
        c = chars(s)
        if c > SPLIT_ABOVE and s["last"] > s["first"]:
            pieces = max(2, math.ceil(c / SPLIT_ABOVE))
            span = list(range(s["first"], s["last"] + 1))
            per = math.ceil(len(span) / pieces)
            for p in range(pieces):
                sub = span[p * per:(p + 1) * per]
                if not sub:
                    continue
                out.append({**s, "first": sub[0], "last": sub[-1], "titles": list(s["titles"]),
                            "cont": p > 0})
        else:
            out.append(dict(s))
    secs = out
    # merge small sections into the next
    def join(a: dict, b: dict) -> None:
        a["last"] = b["last"]
        a["titles"] += [t for t in b["titles"] if not b.get("cont")]
        a["nums"] = a.get("nums", []) + b.get("nums", [])
    while len(secs) > 1:
        small = [i for i, x in enumerate(secs) if chars(x) < MERGE_BELOW]
        if not small:
            break
        i = small[0]
        if i == 0:
            join(secs[0], secs[1]); del secs[1]
        elif i == len(secs) - 1 or chars(secs[i - 1]) <= chars(secs[i + 1]):
            join(secs[i - 1], secs[i]); del secs[i]
        else:
            join(secs[i], secs[i + 1]); del secs[i + 1]
    # adjust to the target count (headed chapters keep their sections, see below)
    while len(secs) > target_n and len(mapped) < 3:
        k = min(range(len(secs) - 1), key=lambda i: chars(secs[i]) + chars(secs[i + 1]))
        a, b = secs[k], secs[k + 1]
        a["last"] = b["last"]
        a["titles"] += [t for t in b["titles"] if not b.get("cont")]
        a["nums"] = a.get("nums", []) + b.get("nums", [])
        del secs[k + 1]
    if len(mapped) >= 3:
        target_n = max(3, min(12, len(secs)))    # the book's own sections (after merge/split) decide the count
    while len(secs) > 12:
        k = min(range(len(secs) - 1), key=lambda i: chars(secs[i]) + chars(secs[i + 1]))
        secs[k]["last"] = secs[k + 1]["last"]
        secs[k]["titles"] += [t for t in secs[k + 1]["titles"] if not secs[k + 1].get("cont")]
        del secs[k + 1]
    while len(secs) < target_n:
        k = max(range(len(secs)), key=lambda i: chars(secs[i]))
        s = secs[k]
        if s["last"] - s["first"] < 1:
            break
        mid = (s["first"] + s["last"]) // 2
        right = {**s, "first": mid + 1, "titles": list(s["titles"][-1:]), "cont": True}
        s["last"] = mid
        secs.insert(k + 1, right)
    # idf over the chapter for sentence scoring
    chunk_sents = {cid: sentences_of(t) for cid, t in chunks}
    df: Counter = Counter()
    for cid in ids:
        for _, _, s in chunk_sents[cid]:
            df.update(set(tokens(s)))
    nsent = max(1, sum(len(v) for v in chunk_sents.values()))
    idf = {t: math.log(1 + nsent / c) for t, c in df.items()}
    parts = []
    n = len(secs)
    for k, s in enumerate(secs, start=1):
        rng = [c for c in range(s["first"], s["last"] + 1) if c in size]
        cand = []
        part_tf: Counter = Counter()
        for cid in rng:
            for a, b, st in chunk_sents[cid]:
                part_tf.update(tokens(st))
        title_toks = set(tokens(" ".join(s["titles"])))
        seen = set()
        for cid in rng:
            for a, b, st in chunk_sents[cid]:
                key = st[:60]
                if key in seen or not good_sentence(st, ch.language):
                    continue
                seen.add(key)
                toks = tokens(st)
                if not toks:
                    continue
                sc = sum(idf.get(t, 1) * min(3, part_tf[t]) for t in set(toks)) / (len(toks) ** 0.5)
                if re.search(r"\b(is called|are called|is known as|are known as|is defined|refers to|means)\b|कहते हैं|कहलाते", st):
                    sc *= 1.4
                if title_toks & set(toks):
                    sc *= 1.2
                cand.append((sc, cid, a, b, st))
        ranked = sorted(cand, key=lambda x: -x[0])
        kp = sorted(ranked[:5 if len(ranked) >= 8 else max(3, min(5, len(ranked)))], key=lambda x: (x[1], x[2]))
        kp = kp[:5]
        digest, used = [], 0
        for sc, cid, a, b, st in sorted(ranked, key=lambda x: -x[0]):
            if used + len(st) + 1 > DIGEST_MAX:
                continue
            digest.append((cid, a, b, st))
            used += len(st) + 1
        digest.sort()
        titles = [t for t in dict.fromkeys(s["titles"]) if t]
        if len(titles) >= 2 and titles[0] == ch.title:
            titles = titles[1:]
        title = titles[0] if titles else f"Part {k}"
        if len(titles) >= 2:
            title = f"{titles[0]} and {titles[1]}"
        if s.get("cont") and len(titles) == 1:
            title = f"{titles[0]} (continued)"
        nums = [x for x in s.get("nums", []) if x]
        parts.append({
            "grade": ch.grade, "subject": ch.subject, "book": ch.book, "code": ch.code, "chapter": ch.chapter,
            "language": ch.language, "k": k, "n": n, "title": title, "heading_no": nums[0] if nums else None,
            "title_src": "heading" if s["src"] == "heading" else ("chapter_title" if k == 1 else "split"),
            "first_id": rng[0], "last_id": rng[-1], "chars": sum(size[c] for c in rng),
            "key_points": [{"t": " ".join(st.split()[:30]) + ("…" if len(st.split()) > 30 else ""), "support_chunk": cid,
                            "support": st} for _, cid, a, b, st in kp],
            "digest": [[cid, a, b] for cid, a, b, _ in digest],
            "digest_text": " ".join(st for *_, st in digest),
        })
    groups = group_parts(n)
    for p in parts:
        p["check_group"] = groups[p["k"] - 1]
    info = {"code": ch.code, "chapter": ch.chapter, "grade": ch.grade, "subject": ch.subject, "book": ch.book,
            "title": ch.title, "n": n, "groups": max(groups) if groups else 0, "numbered_headings": numbered,
            "headings_mapped": len(mapped), "summary_line": summary_line, "teach_last_id": teach_end,
            "total_chars": total}
    return parts, info


def group_parts(n: int) -> list[int]:
    """Parts in groups of two (a three at the end when n is odd); n <= 3 is one group."""
    if n <= 3:
        return [1] * n
    g, out, k = 1, [], 0
    while k < n:
        size = 3 if n - k == 3 else 2
        out += [g] * min(size, n - k)
        k += size
        g += 1
    return out


def extractive_script(part: dict) -> tuple[str, float]:
    """A reading script from the part's own sentences: heading, the digest in book order, a recap line."""
    hi = part["language"] == "hi"
    head = (f"भाग {part['k']}: {part['title']}।" if hi else f"Part {part['k']}: {part['title']}.")
    body, words = [], 0
    sents = re.split(r"(?<=[.!।])\s+", part["digest_text"])
    for s in sents:
        w = len(s.split())
        if words + w > 210:
            break
        body.append(s)
        words += w
    recap = ""
    if part["key_points"]:
        kp = part["key_points"][0]["support"]
        recap = ("याद रखिए: " if hi else "Remember: ") + " ".join(kp.split()[:22]).rstrip(".।") + ("।" if hi else ".")
    text = " ".join([head] + body + ([recap] if recap and recap not in " ".join(body) else []))
    if hi:
        text = repair_hindi(text)[0]
    return text, round(len(text.split()) / WPM, 2)


def main(argv: list[str]) -> int:
    only = set(argv[1:])
    db = sqlite3.connect(f"file:{PACK}?mode=ro", uri=True)
    authored: dict[tuple[str, int, int], dict] = {}
    for f in sorted(AUTHORED.glob("*.json")):
        for row in json.loads(f.read_text(encoding="utf-8")):
            authored[(row["code"], row["chapter"], row["k"])] = row
    rows, infos = [], []
    stats: Counter = Counter()
    for i, ch in enumerate(pack_chapters()):
        if only and ch.code not in only and ch.key not in only:
            continue
        parts, info = plan_chapter(ch, db)
        for p in parts:
            a = authored.get((ch.code, ch.chapter, p["k"]))
            if a and a.get("n") == p["n"]:
                for fld in ("title", "script_en", "script_hinglish", "script_hi", "example_span"):
                    if a.get(fld):
                        p[fld] = a[fld]
                p["script_src"] = "authored"
                stats["authored_parts"] += 1
            else:
                s, mins = extractive_script(p)
                p["script_en" if ch.language == "en" else "script_hi"] = s
                p["script_src"] = "extractive"
            main_script = p.get("script_en") or p.get("script_hi") or ""
            p["minutes"] = round(len(main_script.split()) / WPM, 2)
            p["words"] = len(main_script.split())
        rows.extend(parts)
        infos.append(info)
        stats["chapters"] += 1
        stats["parts"] += len(parts)
        stats["numbered"] += info["numbered_headings"]
        if i % 150 == 0:
            print(f"  {i} {ch.key} n={info['n']} mapped={info['headings_mapped']}", flush=True)
    write_jsonl(WORK / "lesson_plans.jsonl", rows)
    write_jsonl(WORK / "lesson_chapters.jsonl", infos)
    print(f"lesson plans: {stats['chapters']} chapters, {stats['parts']} parts, numbered-heading chapters {stats['numbered']}, "
          f"authored parts {stats['authored_parts']}")
    print("parts per chapter:", Counter(x["n"] for x in infos).most_common())
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
