"""Extracts Ottoman Turkish headwords from a Turkish Wiktionary (Vikisözlük) dump.

Usage: parse_wiktionary.py --dump trwiktionary-YYYYMMDD-pages-articles.xml.bz2 --out entries_wiktionary.tsv

Output columns: arabic, latin, gloss, origin, unsourced (tab-separated,
header line).

Only the `== Osmanlı Türkçesi ==` (or `Osmanlıca`) section of a main
namespace page is read. A row needs both an Arabic-script spelling and a
Latin reading written by an editor:
  - Arabic: the page title when it is in Arabic script, else the
    `{{l|ota|...}}` spellings under `Yazılışlar` (links unwrapped); a
    spelling with any character outside the Arabic script is dropped.
  - Latin: the first `tr=` or non-Arabic positional argument of an
    `{{ota-...|reading}}` head template before any inflection keyword
    (`{{ota-ad|tr=zenb|plural|ذنوب|f1|tr=zünūb}}` reads `zenb`),
    `tr=` of a `{{başlık başı|ota|…}}` head or `{{Osmanlı Türkçesi
    okunuş|reading}}`; when the title is Latin and no template gives a
    reading, the title itself. Letter and affix heads (`harf`, `son ek`)
    give no row. Links such as `{{l|ota|…|tr=…}}` under synonyms are not
    readings.
  - Every reading is its own row with the meaning written under its own
    head: the first two `#` definition lines after that head, links and
    templates removed, joined with `; `. A head without definitions gives
    a row only when the page has no head with definitions.
  - Origin: the first etymology template of the reading's etymology
    (`===Köken N===` section, else the whole Ottoman section):
    `{{köken|ar|…}}`, `{{k|dil=ota|ar}}`, `{{kökenli|ota|ar|…}}` → AR,
    `fa` → FA, `tr`/`ota`/`otk` → TR.
  - Reading text: HTML entities left in the wiki source (`&#39;`) are
    decoded, scholarly letters folded to the plain Turkish alphabet
    (`ā` → `â`, `ḥ` → `h`, `ñ` → `n`, `ô` → `o`), and a reading with any
    other character (digit, `&`, `#`, `;`) gives no row. A hyphen inside a
    one-word spelling's reading that has no space or apostrophe is a
    syllable break the Arabic spelling does not have (`taal-lüm` for
    تعلم) and is dropped; `'l-` article hyphens and izafet hyphens stay.
  - Unsourced: `1` when the Ottoman section carries Vikisözlük's own
    `{{düzenle|…|kaynaksız=e}}` mark (the entry cites no source), or when
    the reading's first letter cannot come from the spelling's first letter
    (`نفرت` read `refret`; `_fits_spelling`). Merged rows with `1` are
    unverified.
The text is CC BY-SA 4.0; the pack that carries these rows takes the same
licence (merge_sources.py).
"""

from __future__ import annotations

import argparse
import bz2
import html
import re
import sys

from tsvio import write_tsv

ARABIC = re.compile(r"[؀-ۿﭐ-﷿ﹰ-﻿]")
# A spelling: Arabic-script letters, spaces and joiners only.
ARABIC_ONLY = re.compile(r"^[\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF\u200C\u200D ]*[\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF][\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF\u200C\u200D ]*$")
LATIN_LETTER = re.compile(r"[A-Za-zÇçĞğİıÖöŞşÜüÂâÎîÛû]")
SECTION = re.compile(r"(?m)^==\s*(?:\[\[)?(Osmanlı Türkçesi|Osmanlıca)(?:\]\])?\s*==\s*$")
LEVEL2 = re.compile(r"(?m)^==[^=].*==\s*$")
# An `ota-*` head template with its arguments (`_ota_head_reading` reads them).
HEAD = re.compile(r"\{\{\s*ota-[^|{}]*(?:\|[^{}]*)?\}\}")
# Positional arguments that start an inflection part (`plural|ذنوب|f1|tr=…`):
# the head's own reading comes before them.
HEAD_KEYWORD = re.compile(r"^(?:plural|pl|çoğul|ç\d*|f\d+|g\d*|head|sg|tekil)$")
# Declension and conjugation tables repeat the reading; they start no sense.
HEAD_NOT = re.compile(r"\{\{\s*ota-(?:[^|{}]*-tablo|çekim)\s*\|")
HEAD_BASLIK = re.compile(r"\{\{\s*başlık başı\s*\|\s*ota\s*\|([^|{}]*)[^{}]*\}\}")
UNSOURCED = re.compile(r"\{\{\s*düzenle\s*\|[^{}]*kaynaksız\s*=\s*e\b")
# Scholarly transcription letters and their plain Turkish-alphabet form.
READING_FOLD = str.maketrans({
    "\u2019": "'", "\u02bc": "'", "\u2018": "'", "\u02bf": "'", "\u02be": "'", "\u02c0": "'", "\u02c1": "'",
    "ŋ": "n", "Ŋ": "N", "ñ": "n", "Ñ": "N",
    "ā": "â", "Ā": "Â", "ī": "î", "Ī": "Î", "ū": "û", "Ū": "Û",
    "ē": "e", "ê": "e", "Ê": "E", "ō": "o", "ô": "o", "Ô": "O",
    "ḥ": "h", "Ḥ": "H", "ḫ": "h", "ṣ": "s", "Ṣ": "S", "ṭ": "t", "Ṭ": "T",
    "ḍ": "d", "Ḍ": "D", "ż": "z", "Ż": "Z", "ẓ": "z", "Ẓ": "Z", "ẕ": "z",
    "ḳ": "k", "Ḳ": "K", "ġ": "ğ", "ṯ": "s", "ḏ": "z",
})
# Everything a plain reading may contain: the Turkish alphabet (no q, w,
# x), circumflex vowels, apostrophe, space, comma and hyphen.
PLAIN_READING = re.compile(r"^[A-PR-VYZa-pr-vyzÇçĞğİıÖöŞşÜüÂâÎîÛû' ,-]+$")
SKIP_POS = {"harf", "son ek", "ön ek", "ek"}
KOKEN_N = re.compile(r"(?m)^===\s*Köken\s*\d+\s*===\s*$")
OKUNUS = re.compile(r"\{\{\s*Osmanlı Türkçesi okunuş\s*\|([^|{}]+)")
SPELLING = re.compile(r"\{\{\s*l\s*\|\s*ota\s*\|([^|{}]+)")
ORIGIN_TEMPLATE = re.compile(r"\{\{\s*(köken|k|kökenli|devralınan)\s*\|([^{}]*)\}\}")
ORIGINS = {"ar": "AR", "Arapça": "AR", "fa": "FA", "tr": "TR", "ota": "TR", "otk": "TR", "trk": "TR"}


def _strip_markup(text: str) -> str:
    # The XML reader decodes one level of entities; an entity the editor
    # typed into the wiki source (`&#39;`) is still encoded here.
    t = html.unescape(text)
    t = re.sub(r"\{\{[^{}]*\}\}", "", t)
    t = re.sub(r"\[\[(?:[^|\]]*\|)?([^\]]*)\]\]", r"\1", t)
    t = re.sub(r"'{2,}", "", t)
    t = re.sub(r"<[^>]+>", "", t)
    return re.sub(r"\s+", " ", t).strip(" .;,:")


def _section(text: str) -> str | None:
    m = SECTION.search(text)
    if not m:
        return None
    rest = text[m.end():]
    nxt = LEVEL2.search(rest)
    return rest[: nxt.start()] if nxt else rest


def _clean_reading(text: str) -> str:
    """The reading in plain Latin: soft hyphens dropped, typographic
    apostrophes and `ʿ`/`ʾ` as `'`, scholarly letters folded
    (`READING_FOLD`), and a capital inside a word (a typo such as
    `taayYün`) lowered; empty when it has fewer than two Latin letters or
    any character outside `PLAIN_READING`."""
    t = _strip_markup(text).strip().replace("\u00ad", "").translate(READING_FOLD)
    if any(c.isupper() for w in re.split(r"[\s-]+", t) for c in w[1:]):
        t = t.replace("I", "ı").replace("İ", "i").lower()
    return t if len(LATIN_LETTER.findall(t)) >= 2 and PLAIN_READING.match(t) else ""


def _reading_for(spelling: str, reading: str) -> str:
    """`reading` as written for `spelling`: syllable hyphens dropped when
    the spelling is one word (no space, no ZWNJ) and the reading has no
    space or apostrophe, where a hyphen marks an izafet or the `'l-`
    article."""
    if " " in spelling or "\u200c" in spelling or " " in reading or "'" in reading:
        return reading
    return reading.replace("-", "")


# Latin letters a reading may start with, by the first letter of its Arabic
# spelling (after `merge_sources.key_form`-style folding of Arabic kaf/ye).
# A long vowel counts as its short one and `'` is skipped.
VOWELS = "aeıioöuü"
FIRST_LETTER = {
    "ا": VOWELS, "آ": "a", "أ": VOWELS, "إ": "ie", "ع": VOWELS, "ء": VOWELS, "ئ": VOWELS + "y",
    "ب": "bp", "پ": "p", "ت": "td", "ث": "s", "ج": "cç", "چ": "ç", "ح": "h", "خ": "h",
    "د": "dt", "ذ": "z", "ر": "r", "ز": "z", "ژ": "j", "س": "s", "ش": "ş", "ص": "s",
    "ض": "zd", "ط": "td", "ظ": "z", "غ": "gğ", "ف": "f", "ق": "k", "ك": "kgğn",
    "ک": "kgğn", "گ": "g", "ڭ": "kgn", "ل": "l", "م": "m", "ن": "n", "و": "vouöü",
    "ه": "he", "ة": "h", "ی": "yiı", "ي": "yiı", "ى": "yiı",
}
PLAIN_VOWEL = str.maketrans("âîû", "aiu")


def _fits_spelling(spelling: str, reading: str) -> bool:
    """Whether every comma-separated variant of `reading` can be read from
    `spelling` by its first letter: word by word (space-separated) when
    both have the same number of words, else the first word only. A word
    with the article `ال` assimilates (`ümmü'l-habâis`), so it is not
    checked; a first letter outside `FIRST_LETTER` passes."""
    arabic = spelling.split()
    for variant in reading.split(","):
        latin = variant.lower().translate(PLAIN_VOWEL).split()
        pairs = list(zip(arabic, latin)) if len(arabic) == len(latin) else list(zip(arabic[:1], latin[:1]))
        for a, l in pairs:
            letters = [c for c in a if c in FIRST_LETTER]
            first = l.lstrip("'")[:1]
            if a.startswith("ال") or not letters or not first:
                continue
            if first not in FIRST_LETTER[letters[0]]:
                return False
    return True


def _origin(text: str) -> str:
    """Origin of the first etymology template in `text`: `{{köken|ar|…}}`,
    `{{k|dil=ota|fa}}`, `{{kökenli|ota|ar|…}}`, `{{devralınan|ota|trk-pro|…}}`
    → AR, FA or TR."""
    for m in ORIGIN_TEMPLATE.finditer(text):
        args = [a.strip() for a in m.group(2).split("|") if "=" not in a]
        if m.group(1) in ("kökenli", "devralınan"):
            args = args[1:]
        for a in args[:1]:
            code = ORIGINS.get(a) or ORIGINS.get(a.split("-")[0])
            if code:
                return code
    return ""


def _segments(body: str) -> list[str]:
    """`body` split at numbered etymology headings (`===Köken 1===`); the
    whole body when there are none."""
    starts = [m.start() for m in KOKEN_N.finditer(body)]
    if not starts:
        return [body]
    return [body[: starts[0]]] + [body[a:b] for a, b in zip(starts, starts[1:] + [len(body)])]


def _ota_head_reading(template: str) -> str:
    """Reading of an `ota-*` head template: the first `tr=` or the first
    positional argument that is not in Arabic script, whichever comes first,
    read up to the first inflection keyword (`plural`, `f1`, …), after which
    `tr=` belongs to an inflected form. Other named arguments (`baş=`,
    `pl=`) are skipped. Empty when the head gives no reading."""
    for arg in template.strip("{}").split("|")[1:]:
        name, eq, value = arg.partition("=")
        if eq:
            if name.strip() == "tr" and value.strip():
                return value.strip()
            continue
        arg = arg.strip()
        if not arg or ARABIC.search(arg):
            continue
        if HEAD_KEYWORD.match(arg):
            break
        return arg
    return ""


def _head_reading(line: str) -> tuple[str, bool] | None:
    """(reading, skip) of a head template on `line`: `{{ota-ad|reading}}`,
    `{{ota-ad|tr=reading|plural|…}}`, `{{başlık başı|ota|pos|tr=reading}}`
    or `{{Osmanlı Türkçesi okunuş|…}}`. `skip` marks a letter or affix
    head, whose definitions are no word meaning. `None` when the line has
    no head template; an empty reading when the head gives none (its
    definitions then belong to no reading)."""
    m = HEAD.search(line)
    if m and not HEAD_NOT.match(m.group(0)):
        return _ota_head_reading(m.group(0)), False
    m = HEAD_BASLIK.search(line)
    if m:
        tr = re.search(r"\|\s*tr\s*=\s*([^|{}]+)", m.group(0))
        skip = m.group(1).strip() in SKIP_POS
        return (tr.group(1) if tr else ""), skip
    m = OKUNUS.search(line)
    if m:
        return m.group(1), False
    return None


def _blocks(segment: str) -> list[dict]:
    """Readings of one etymology, each with the `#` definition lines that
    follow its head template (at most two)."""
    blocks: list[dict] = []
    current: dict | None = None
    for line in segment.splitlines():
        head = _head_reading(line)
        if head is not None:
            raw, skip = head
            reading = _clean_reading(raw) if raw else ""
            if skip or not reading or reading.startswith("-"):
                current = None
            elif current is not None and current["latin"] == reading:
                pass
            else:
                current = next((b for b in blocks if b["latin"] == reading), None)
                if current is None:
                    current = {"latin": reading, "defs": []}
                    blocks.append(current)
            continue
        if current is not None and re.match(r"^#(?![:*#])", line) and len(current["defs"]) < 2:
            d = _strip_markup(line[1:])
            if d:
                current["defs"].append(d)
    return blocks


def parse_page(title: str, text: str) -> list[dict]:
    body = _section(text)
    if body is None:
        return []
    title_arabic = bool(ARABIC.search(title))
    if title_arabic:
        spellings = [title.strip()] if ARABIC_ONLY.match(title.strip()) else []
    else:
        spellings = []
        for m in SPELLING.finditer(body):
            s = _strip_markup(m.group(1))
            if ARABIC_ONLY.match(s) and s not in spellings:
                spellings.append(s)
    if not spellings:
        return []
    unsourced = "1" if UNSOURCED.search(body) else "0"
    readings: list[dict] = []
    for seg in _segments(body):
        origin = _origin(seg)
        for b in _blocks(seg):
            known = next((r for r in readings if r["latin"] == b["latin"]), None)
            if known is None:
                readings.append({"latin": b["latin"], "defs": b["defs"], "origin": origin})
            else:
                known["defs"] = (known["defs"] + b["defs"])[:2]
                known["origin"] = known["origin"] or origin
    with_defs = [r for r in readings if r["defs"]]
    readings = with_defs or readings[:1]
    if not readings and not title_arabic and LATIN_LETTER.search(title):
        defs = []
        for line in body.splitlines():
            if re.match(r"^#(?![:*#])", line) and len(defs) < 2:
                d = _strip_markup(line[1:])
                if d:
                    defs.append(d)
        latin = _clean_reading(title)
        readings = [{"latin": latin, "defs": defs, "origin": _origin(body)}] if latin else []
    return [
        {"arabic": s, "latin": _reading_for(s, r["latin"]), "gloss": "; ".join(r["defs"]),
         "origin": r["origin"], "unsourced": unsourced if _fits_spelling(s, r["latin"]) else "1"}
        for r in readings
        for s in spellings
    ]


def pages(path: str):
    """(title, namespace, text) of every page in a MediaWiki XML dump."""
    opener = bz2.open if path.endswith(".bz2") else open
    title = ns = None
    buf: list[str] | None = None
    with opener(path, "rt", encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if s.startswith("<title>"):
                title = html.unescape(s[7:-8])
            elif s.startswith("<ns>"):
                ns = s[4:-5]
            elif buf is None and "<text" in line:
                start = line.split(">", 1)[1] if ">" in line else ""
                if start.rstrip().endswith("</text>") or line.rstrip().endswith("/>"):
                    yield title, ns, html.unescape(start.rsplit("</text>", 1)[0])
                else:
                    buf = [start]
            elif buf is not None:
                if "</text>" in line:
                    buf.append(line.rsplit("</text>", 1)[0])
                    yield title, ns, html.unescape("".join(buf))
                    buf = None
                else:
                    buf.append(line)


COLUMNS = ("arabic", "latin", "gloss", "origin", "unsourced")


def write_rows(path, rows: list[dict]) -> None:
    """Sorted rows as plain tab-separated text (`tsvio.write_tsv`)."""
    rows = sorted(rows, key=lambda r: tuple(r.get(k, "") for k in COLUMNS))
    write_tsv(path, list(COLUMNS), [[r.get(k, "") for k in COLUMNS] for r in rows])


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--dump", required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args(argv)
    rows = []
    sections = 0
    for title, ns, text in pages(a.dump):
        if ns != "0" or not SECTION.search(text):
            continue
        sections += 1
        rows.extend(parse_page(title, text))
    write_rows(a.out, rows)
    print(f"sections {sections} rows {len(rows)}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
