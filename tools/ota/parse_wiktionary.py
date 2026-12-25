"""Extracts Ottoman Turkish headwords from a Turkish Wiktionary (Vikisözlük) dump.

Usage: parse_wiktionary.py --dump trwiktionary-YYYYMMDD-pages-articles.xml.bz2 --out entries_wiktionary.tsv

Output columns: arabic, latin, gloss, origin (tab-separated, header line).

Only the `== Osmanlı Türkçesi ==` (or `Osmanlıca`) section of a main
namespace page is read. A row needs both an Arabic-script spelling and a
Latin reading written by an editor:
  - Arabic: the page title when it is in Arabic script, else the
    `{{l|ota|...}}` spellings under `Yazılışlar` (links unwrapped); a
    spelling with any character outside the Arabic script is dropped.
  - Latin: the first argument of an `{{ota-...|reading}}` head template,
    `tr=` of a head template or `{{Osmanlı Türkçesi okunuş|reading}}`; when
    the title is Latin and no template gives a reading, the title itself.
  - Gloss: the first two `#` definition lines, links and templates removed,
    joined with `; `.
  - Origin: `{{köken|ar|...}}` / `{{köken|ota|ar|...}}` → AR, `fa` → FA,
    `tr`/`ota`/`otk` → TR.
The text is CC BY-SA 4.0; the pack that carries these rows takes the same
licence (merge_sources.py).
"""

from __future__ import annotations

import argparse
import bz2
import html
import re
import sys

ARABIC = re.compile(r"[؀-ۿﭐ-﷿ﹰ-﻿]")
# A spelling: Arabic-script letters, spaces and joiners only.
ARABIC_ONLY = re.compile(r"^[\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF\u200C\u200D ]*[\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF][\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF\u200C\u200D ]*$")
LATIN_LETTER = re.compile(r"[A-Za-zÇçĞğİıÖöŞşÜüÂâÎîÛû]")
SECTION = re.compile(r"(?m)^==\s*(?:\[\[)?(Osmanlı Türkçesi|Osmanlıca)(?:\]\])?\s*==\s*$")
LEVEL2 = re.compile(r"(?m)^==[^=].*==\s*$")
HEAD = re.compile(r"\{\{\s*ota-[^|{}]*\|([^|{}=]+)")
HEAD_TR = re.compile(r"\{\{[^{}]*\|\s*tr\s*=\s*([^|{}]+)")
OKUNUS = re.compile(r"\{\{\s*Osmanlı Türkçesi okunuş\s*\|([^|{}]+)")
SPELLING = re.compile(r"\{\{\s*l\s*\|\s*ota\s*\|([^|{}]+)")
ORIGIN = re.compile(r"\{\{\s*köken\s*\|(?:\s*ota\s*\|)?\s*([a-z]{2,3})\b")
ORIGINS = {"ar": "AR", "fa": "FA", "tr": "TR", "ota": "TR", "otk": "TR"}


def _strip_markup(text: str) -> str:
    t = re.sub(r"\{\{[^{}]*\}\}", "", text)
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
    """The reading in plain Latin: typographic apostrophes and `ʿ`/`ʾ` as
    `'`, sağır kef `ŋ` as `n`, and a capital inside a word (a typo such as
    `taayYün`) lowered; empty when it has fewer than two Latin letters or
    any Arabic-script letter."""
    t = _strip_markup(text).strip().translate(str.maketrans("’ʼ‘ʿʾŋŊ", "'''''nN"))
    if any(c.isupper() for w in re.split(r"[\s-]+", t) for c in w[1:]):
        t = t.replace("I", "ı").replace("İ", "i").lower()
    return t if len(LATIN_LETTER.findall(t)) >= 2 and not ARABIC.search(t) else ""


def parse_page(title: str, text: str) -> list[dict]:
    body = _section(text)
    if body is None:
        return []
    readings = []
    for m in list(HEAD.finditer(body)) + list(OKUNUS.finditer(body)) + list(HEAD_TR.finditer(body)):
        r = _clean_reading(m.group(1))
        if r and r not in readings:
            readings.append(r)
    title_arabic = bool(ARABIC.search(title))
    if title_arabic:
        spellings = [title.strip()] if ARABIC_ONLY.match(title.strip()) else []
    else:
        spellings = []
        for m in SPELLING.finditer(body):
            s = _strip_markup(m.group(1))
            if ARABIC_ONLY.match(s) and s not in spellings:
                spellings.append(s)
        if not readings and LATIN_LETTER.search(title):
            readings = [title.strip()]
    if not spellings or not readings:
        return []
    defs = []
    for line in body.splitlines():
        if re.match(r"^#(?![:*#])", line):
            d = _strip_markup(line[1:])
            if d:
                defs.append(d)
        if len(defs) == 2:
            break
    origin = ""
    m = ORIGIN.search(body)
    if m:
        origin = ORIGINS.get(m.group(1), "")
    return [
        {"arabic": s, "latin": readings[0], "gloss": "; ".join(defs), "origin": origin}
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


COLUMNS = ("arabic", "latin", "gloss", "origin")


def write_rows(path, rows: list[dict]) -> None:
    """Sorted rows as plain tab-separated text (no quoting; tabs and line
    breaks inside a field become one space)."""
    rows = sorted(rows, key=lambda r: tuple(r[k] for k in COLUMNS))
    lines = ["\t".join(COLUMNS)]
    lines += ["\t".join(re.sub(r"[\t\r\n]+", " ", r[k]).strip() for k in COLUMNS) for r in rows]
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write("\n".join(lines) + "\n")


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
