"""Turns OCR output of Redhouse, A Turkish and English Lexicon (1890) pages into entry rows.

Usage: parse_redhouse.py --pages DIR --ocr-json DIR --out entries_redhouse.tsv

`--ocr-json` holds one `NAME.json` per page image `NAME.png` in `--pages`
(the images are only checked to exist; the reading is in the JSON):

  {"page": 282,                       printed page number
   "lines": [{"segments": [           one column line, reading order
       {"script": "latin" | "arabic", "text": "...", "level": "OK" | "CHECK" | "UNREADABLE"}]}]}

Lines come column by column, top to bottom. A Redhouse entry starts with
its origin mark (`A.`, `P.`, `T.`), then the Arabic-script headword, then
the reading in Redhouse's own romanization, the part of speech and the
English senses; the senses run on over the following lines until the next
entry. Output columns: arabic, latin_scholarly, latin, gloss_en, ocr_level,
page, origin. `ocr_level` is the headword's word level from the Ottoman
recognizer; the Latin side is read by Latin v5.

Romanization → plain Latin (`plain_latin`) is mechanical, by the tables
below: dotted and accented consonants lose their marks, digraphs become
Turkish letters, long vowels lose their macron, and a circumflex is put
back only on the words of `CIRCUMFLEX_WORDS`, where it tells two words
apart. A leading `ʿ` is dropped; inside a word it becomes `'`.
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import sys
import unicodedata
from pathlib import Path

# Single letters, after NFC. Both the academic scheme (ḳ ḥ ṣ ż ṭ ẓ ḍ) and
# Redhouse's 1890 marks (macron and breve vowels) are covered.
LETTERS = {
    "ḳ": "k", "ḥ": "h", "ṣ": "s", "ż": "z", "ẓ": "z", "ṭ": "t", "ḍ": "d", "ẕ": "z",
    "s̱": "s", "ḫ": "h", "ġ": "ğ", "ñ": "n", "ŋ": "n", "q": "k",
    "ā": "a", "ă": "a", "ē": "e", "ĕ": "e", "ī": "i", "ĭ": "i",
    "ō": "o", "ŏ": "o", "ū": "u", "ŭ": "u",
    "Ḳ": "K", "Ḥ": "H", "Ṣ": "S", "Ż": "Z", "Ẓ": "Z", "Ṭ": "T", "Ḍ": "D", "Q": "K",
    "Ā": "A", "Ē": "E", "Ī": "I", "Ō": "O", "Ū": "U",
    "’": "'", "ʾ": "'", "ʼ": "'",
}
# Redhouse digraphs, applied after LETTERS.
DIGRAPHS = [("sh", "ş"), ("ch", "ç"), ("gh", "ğ"), ("kh", "h"), ("zh", "j"), ("dh", "z"), ("th", "s")]
# Words whose circumflex separates them from another word (spec 8.4 target
# spelling): plain form → spelling with circumflex.
CIRCUMFLEX_WORDS = {
    "hal": "hâl",
    "alem": "âlem",
    "katib": "kâtib",
    "kar": "kâr",
    "adet": "âdet",
    "ama": "âmâ",
}
ORIGINS = {"A": "AR", "P": "FA", "T": "TR"}
ORIGIN_MARK = re.compile(r"^\s*((?:[APT]\.\s*)+)$")
POS = re.compile(
    r"^\s*(?:(?:a|s|v\.?\s?[ti]|vn|adv|prep|conj|interj|pron|n|pl|part|postp|int)\.?"
    r"(?:\s*(?:&|and|or)\s*)?\s*,?\s*)+"
)
SENSE_NUMBER = re.compile(r"^\s*1\s*\.\s*")


def plain_latin(text: str) -> str:
    t = unicodedata.normalize("NFC", text.strip())
    t = re.sub(r"(^|[\s-])ʿ", r"\1", t)
    t = t.replace("ʿ", "'")
    t = "".join(LETTERS.get(c, c) for c in t)
    t = unicodedata.normalize("NFC", "".join(
        c for c in unicodedata.normalize("NFD", t) if unicodedata.category(c) != "Mn" or c in "̧̇̈̆"
    ))
    for a, b in DIGRAPHS:
        t = t.replace(a, b)
    parts = re.split(r"([\s-])", t)
    return "".join(CIRCUMFLEX_WORDS.get(p.lower(), p) if p.lower() in CIRCUMFLEX_WORDS else p for p in parts)


def origin_of(mark: str) -> str:
    letters = re.findall(r"[APT]", mark)
    kinds = {ORIGINS[letter] for letter in letters}
    if not kinds:
        return ""
    return kinds.pop() if len(kinds) == 1 else "MIX"


def first_sense(text: str) -> str:
    t = SENSE_NUMBER.sub("", text.strip())
    m = re.search(r"(?<!\bq)(?<!\bv)[.;](?:\s|$)", t)
    return (t[: m.start()] if m else t).strip(" ,")


def parse_entry(mark: str, arabic: str, latin_text: str) -> dict | None:
    """One Redhouse entry from its origin mark, headword and Latin text
    (reading, part of speech, senses); `None` when a part is missing."""
    arabic = arabic.strip()
    m = re.match(r"^\s*([^,]+?)\s*,(.*)$", latin_text.strip(), re.S)
    if not arabic or not m:
        return None
    reading = m.group(1).strip()
    if not re.search(r"[A-Za-zÀ-ž]", reading):
        return None
    rest = POS.sub("", m.group(2), count=1)
    return {
        "arabic": arabic,
        "latin_scholarly": reading,
        "latin": plain_latin(reading),
        "origin": origin_of(mark),
        "gloss_en": first_sense(rest),
    }


def entries_from_page(page: dict) -> list[dict]:
    rows: list[dict] = []
    current: dict | None = None
    for line in page.get("lines", []):
        segs = line.get("segments", [])
        start = (
            len(segs) >= 3
            and segs[0].get("script") == "latin"
            and ORIGIN_MARK.match(segs[0].get("text", ""))
            and segs[1].get("script") == "arabic"
            and segs[2].get("script") == "latin"
        )
        if start:
            if current:
                rows.append(current)
            text = " ".join(s.get("text", "") for s in segs[2:] if s.get("script") == "latin")
            current = {"mark": segs[0]["text"], "arabic": segs[1]["text"],
                       "level": segs[1].get("level", "CHECK"), "text": text}
        elif current is not None:
            current["text"] += " " + " ".join(s.get("text", "") for s in segs if s.get("script") == "latin")
    if current:
        rows.append(current)
    out = []
    for r in rows:
        e = parse_entry(r["mark"], r["arabic"], r["text"])
        if e:
            e["ocr_level"] = r["level"]
            e["page"] = str(page.get("page", ""))
            out.append(e)
    return out


COLUMNS = ["arabic", "latin_scholarly", "latin", "gloss_en", "ocr_level", "page", "origin"]


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--pages", required=True)
    p.add_argument("--ocr-json", required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args(argv)
    rows = []
    for jf in sorted(Path(a.ocr_json).glob("*.json")):
        if not (Path(a.pages) / f"{jf.stem}.png").exists():
            print(f"skip {jf.name}: no page image", file=sys.stderr)
            continue
        rows.extend(entries_from_page(json.loads(jf.read_text(encoding="utf-8"))))
    with open(a.out, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE, escapechar="\\")
        w.writerow(COLUMNS)
        for r in rows:
            w.writerow([re.sub(r"[\t\r\n\\]+", " ", str(r[c])) for c in COLUMNS])
    print(f"entries {len(rows)}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
