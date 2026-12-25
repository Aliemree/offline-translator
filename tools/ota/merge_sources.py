"""Merges the Ottoman lexicon sources into the input directory of `ota_lex_build`.

Usage:
  merge_sources.py [--redhouse entries_redhouse.tsv] [--wiktionary entries_wiktionary.tsv]
                   [--fallback pairs.tsv] [--latoc-freq counts.tsv] [--o2t o2t.tsv]
                   [--kamus kamus.tsv] [--redhouse-unverified]
                   [--holdout-seed 24] [--holdout 2000] [--holdout-source redhouse|wiktionary]
                   [--created YYYY-MM-DD]
                   --out DIR

Inputs (UTF-8, tab-separated, header line):
  redhouse    arabic, latin_scholarly, latin, gloss_en, ocr_level, page  (parse_redhouse.py)
  wiktionary  arabic, latin, gloss, origin                              (parse_wiktionary.py)
  fallback    arabic, latin                  rule-based Arabic spellings of Latin words
  latoc-freq  latin, count
  o2t         latin, modern                  one modern equivalent per row
  kamus       arabic, definition

Rules (spec 8.5, 19.1, 19.2, 19.4):
  - S5a: `--holdout` distinct headwords drawn with `random.Random(seed)` from
    the Redhouse rows whose headword was read `OK` (`--holdout-source
    wiktionary`: from the Vikisözlük rows, whose spelling and reading are
    both editor-written). They go to `DIR/s5a.tsv`
    and every row of every source whose headword folds to the same key
    (`leak_key`) is dropped, so the pack never answers them from memory.
  - Source priority Redhouse > Vikisözlük > fallback pair: for one key only
    the highest source's readings are kept; a lower source that gives the
    same reading adds its source id.
  - `unverified`: fallback pairs always; Redhouse rows read `CHECK`; every
    Redhouse row with `--redhouse-unverified` (sample error rate over 10 %).
  - `freq = min(65535, round(1000 * ln(1 + count)))`, count per Latin form.
  - `modern`, at most 3: Ottoman2Turkish equivalents first, then the first
    short (at most 3 words) part of the Kâmûs definition, then the first
    short part of the Vikisözlük meaning of the same reading.
  - `safe_replace` only for a one-word headword whose first modern
    equivalent is one word and whose record is verified.
  - Headwords with a space go to `phrases.tsv`.
  - The pack is CC-BY-SA-4.0 when any Vikisözlük row reaches it, otherwise
    public domain; attribution and `LICENSES/` come from `tools/ota/sources.json`.

Output is byte-stable: the same inputs give the same files in any row order.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import random
import re
import shutil
import sys
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path

TOOLS = Path(__file__).resolve().parent

REDHOUSE_PART1 = "redhouse1890"
REDHOUSE_PART2 = "redhouse1890-part2"
WIKTIONARY = "trwiktionary-ota"
FALLBACK = "fallback-pairs"
# Printed page from which the body continues in Part 2 (sources.json).
PART2_FIRST_PAGE = 1000

TIER = {REDHOUSE_PART1: 0, REDHOUSE_PART2: 0, WIKTIONARY: 1, FALLBACK: 2}

ENTRY_COLUMNS = [
    "key", "latin", "latin_scholarly", "pos", "origin", "harmony",
    "freq", "modern", "gloss", "source_ids", "safe_replace", "unverified",
]
MAX_MODERN = 3
MAX_SHORT_WORDS = 3
MAX_GLOSS_CHARS = 120
MAX_RECORDS_PER_KEY = 255
# Longest phrase the pack takes (`ota::lexicon::MAX_PHRASE_WORDS`).
MAX_PHRASE_WORDS = 8

HARAKAT = set(range(0x064B, 0x0660)) | {0x0670, 0x0640, 0x200C, 0x200D}
HAMZA_COMPOSE = {
    ("ا", "ٓ"): "آ",
    ("ا", "ٔ"): "أ",
    ("ا", "ٕ"): "إ",
    ("و", "ٔ"): "ؤ",
    ("ی", "ٔ"): "ئ",
    ("ه", "ٔ"): "ۀ",
    ("ە", "ٔ"): "ۀ",
}
PACK_FOLD = {
    "ۀ": "ه", "ة": "ه",
    "أ": "ا", "إ": "ا", "ٱ": "ا",
    "ڭ": "ک", "ݣ": "ک", "گ": "ک",
}
BACK_VOWELS = set("aıou")
FRONT_VOWELS = set("eiöü")
LONG_VOWELS = set("âûî")


def key_form(word: str) -> str:
    """Python twin of `ota::normalize::key_form` on presentation-folded text:
    harakat, tatweel, ZWNJ/ZWJ dropped, combining hamza and madda composed,
    Arabic kaf/ye as Persian, Persian digits as Arabic-Indic."""
    out: list[str] = []
    for c in unicodedata.normalize("NFKC", word.strip()):
        cp = ord(c)
        if 0x0653 <= cp <= 0x0655:
            if out and (out[-1], c) in HAMZA_COMPOSE:
                out[-1] = HAMZA_COMPOSE[(out[-1], c)]
            continue
        if cp in HARAKAT:
            continue
        if c == "ك":
            out.append("ک")
        elif c in "يى":
            out.append("ی")
        elif 0x06F0 <= cp <= 0x06F9:
            out.append(chr(cp - 0x06F0 + 0x0660))
        else:
            out.append(c)
    return "".join(out)


def match_key(word: str) -> str:
    """The key `ota::lexicon::pack_key` stores `word` under."""
    return "".join(PACK_FOLD.get(c, c) for c in key_form(word))


def leak_key(word: str) -> str:
    """`match_key` folded further, so that every spelling `Lexicon::lookup`
    can reach through its fallbacks (izafet ending, alef/madda swap) and a
    dropped final hamza share one key. Used only to keep S5a out of the pack."""
    k = match_key(word).replace("آ", "ا")
    if k.endswith("ء") and len(k) > 2:
        k = k[:-1]
    if k.endswith("ئ") and len(k) > 2:
        k = k[:-1]
    elif k.endswith("ی") and len(k) > 2 and k[-2] in "او":
        k = k[:-1]
    return k


def freq(count: int) -> int:
    return min(65535, round(1000 * math.log1p(max(0, count))))


def latin_fold(text: str) -> str:
    """Latin form for matching across sources: lower case, circumflex dropped."""
    t = text.strip().lower()
    return t.translate(str.maketrans("âîû", "aiu"))


def short_part(text: str) -> str | None:
    """First part of a definition up to `;`, `,`, `.` or `:` when it has at
    most `MAX_SHORT_WORDS` words and no Arabic-script letter, bracket or
    wiki markup; `None` otherwise."""
    part = re.split(r"[;,.:]", text.strip(), maxsplit=1)[0].strip()
    if re.search(r"[\u0600-\u06FF()\[\]{}=|<>]", part):
        return None
    words = part.split()
    if not words or len(words) > MAX_SHORT_WORDS:
        return None
    return " ".join(words)


def harmony(latin: str) -> str:
    """`BACK` or `FRONT` from the last vowel; empty when the last vowel is
    long (â, û, î), whose suffix vowel depends on the consonant before it."""
    for c in reversed(latin.lower()):
        if c in LONG_VOWELS:
            return ""
        if c in BACK_VOWELS:
            return "BACK"
        if c in FRONT_VOWELS:
            return "FRONT"
    return ""


@dataclass
class Row:
    arabic: str
    latin: str
    source: str
    verified: bool
    latin_scholarly: str = ""
    gloss: str = ""
    origin: str = ""


@dataclass
class Entry:
    key: str
    latin: str
    latin_scholarly: str = ""
    pos: str = ""
    origin: str = ""
    harmony: str = ""
    freq: int = 0
    modern: list[str] = field(default_factory=list)
    gloss: str = ""
    source_ids: list[str] = field(default_factory=list)
    safe_replace: bool = False
    unverified: bool = False


@dataclass
class MergeResult:
    entries: list[Entry]
    phrases: list[Entry]
    holdout: list[dict]
    counts: dict


def redhouse_source(page: str) -> str:
    try:
        return REDHOUSE_PART2 if int(page) >= PART2_FIRST_PAGE else REDHOUSE_PART1
    except ValueError:
        return REDHOUSE_PART1


def select_holdout(candidates: list[dict], n: int, seed: int) -> tuple[set[str], list[dict]]:
    """`n` distinct one-word headwords of at least two letters (letter
    names are no test of reading) of `candidates`, drawn by `seed`, and
    every candidate row under them."""
    by_key: dict[str, list[dict]] = {}
    for r in candidates:
        if " " not in r["arabic"].strip() and len(match_key(r["arabic"])) >= 2:
            by_key.setdefault(leak_key(r["arabic"]), []).append(r)
    keys = sorted(by_key)
    chosen = sorted(random.Random(seed).sample(keys, min(n, len(keys)))) if n > 0 else []
    rows = []
    for k in chosen:
        rows.extend(sorted(by_key[k], key=lambda r: (r["arabic"], r["latin"], r.get("page", ""), r.get("gloss", ""))))
    return set(chosen), rows


def merge(
    redhouse: list[dict],
    wiktionary: list[dict],
    fallback: list[dict],
    latin_counts: dict[str, int],
    o2t: dict[str, list[str]],
    kamus: dict[str, str],
    holdout: int,
    seed: int,
    redhouse_unverified: bool = False,
    holdout_source: str = "redhouse",
) -> MergeResult:
    if holdout_source == "redhouse":
        candidates = [r for r in redhouse if r.get("ocr_level") == "OK"]
    elif holdout_source == "wiktionary":
        candidates = list(wiktionary)
    else:
        raise ValueError(f"unknown holdout source {holdout_source!r}")
    held, holdout_rows = select_holdout(candidates, holdout, seed)

    rows: list[Row] = []
    for r in redhouse:
        rows.append(Row(
            arabic=r["arabic"], latin=r["latin"], source=redhouse_source(r.get("page", "")),
            verified=r.get("ocr_level") == "OK" and not redhouse_unverified,
            latin_scholarly=r.get("latin_scholarly", ""), gloss=r.get("gloss_en", ""),
            origin=r.get("origin", ""),
        ))
    for r in wiktionary:
        rows.append(Row(arabic=r["arabic"], latin=r["latin"], source=WIKTIONARY, verified=True,
                        gloss=r.get("gloss", ""), origin=r.get("origin", "")))
    for r in fallback:
        rows.append(Row(arabic=r["arabic"], latin=r["latin"], source=FALLBACK, verified=False))

    dropped = 0
    groups: dict[str, list[Row]] = {}
    for row in rows:
        words = [w for w in row.arabic.split() if key_form(w)]
        latin = row.latin.strip()
        if len(words) > MAX_PHRASE_WORDS:
            continue
        if not words or not latin:
            continue
        if any(leak_key(w) in held for w in words) and len(words) == 1:
            dropped += 1
            continue
        key = " ".join(key_form(w) for w in words)
        row.arabic, row.latin = key, ",".join(v.strip() for v in latin.split(",") if v.strip())
        groups.setdefault(" ".join(match_key(w) for w in words), []).append(row)

    counts_fold = {}
    for latin, count in latin_counts.items():
        f = latin_fold(latin)
        counts_fold[f] = max(counts_fold.get(f, 0), int(count))
    o2t_fold: dict[str, list[str]] = {}
    for latin, modern in o2t.items():
        o2t_fold.setdefault(latin_fold(latin), []).extend(modern)
    kamus_key = {match_key(k): v for k, v in sorted(kamus.items())}

    entries: list[Entry] = []
    phrases: list[Entry] = []
    for gkey in sorted(groups):
        group = groups[gkey]
        top = min(TIER[r.source] for r in group)
        readings: dict[str, list[Row]] = {}
        for r in sorted(group, key=lambda r: (TIER[r.source], r.arabic, r.latin, r.gloss, r.source)):
            if TIER[r.source] == top:
                readings.setdefault(latin_fold(r.latin), []).append(r)
        for r in group:
            if TIER[r.source] != top and latin_fold(r.latin) in readings:
                readings[latin_fold(r.latin)].append(r)
        records = []
        for fold in sorted(readings)[:MAX_RECORDS_PER_KEY]:
            rs = readings[fold]
            head = rs[0]
            top_rows = [r for r in rs if TIER[r.source] == top]
            modern: list[str] = list(o2t_fold.get(fold, []))
            if len(readings) == 1 and gkey in kamus_key:
                short = short_part(kamus_key[gkey])
                if short:
                    modern.append(short)
            for r in rs:
                if r.source == WIKTIONARY and r.gloss:
                    short = short_part(r.gloss)
                    if short:
                        modern.append(short)
            modern = list(dict.fromkeys(m for m in modern if m))[:MAX_MODERN]
            unverified = not any(r.verified for r in top_rows)
            gloss = next((r.gloss for r in rs if r.gloss), "")[:MAX_GLOSS_CHARS].strip()
            origin = next((r.origin for r in rs if r.origin), "")
            scholarly = next((r.latin_scholarly for r in rs if r.latin_scholarly), "")
            entry = Entry(
                key=head.arabic,
                latin=head.latin,
                latin_scholarly="" if scholarly == head.latin else scholarly,
                origin=origin,
                harmony=harmony(head.latin),
                freq=freq(counts_fold.get(fold, 0)),
                modern=modern,
                gloss=gloss,
                source_ids=sorted({r.source for r in rs}, key=lambda s: (TIER[s], s)),
                unverified=unverified,
            )
            entry.safe_replace = (
                bool(modern) and " " not in modern[0] and " " not in entry.key and not unverified
            )
            records.append(entry)
        (phrases if " " in gkey else entries).extend(records)

    counts = {
        "entries": len(entries),
        "phrases": len(phrases),
        "holdout_source": holdout_source,
        "holdout_keys": len(held),
        "holdout_rows": len(holdout_rows),
        "rows_dropped_for_holdout": dropped,
        "verified": sum(not e.unverified for e in entries),
        "safe_replace": sum(e.safe_replace for e in entries),
        "with_modern": sum(bool(e.modern) for e in entries),
        "by_source": {
            s: sum(s in e.source_ids for e in entries + phrases)
            for s in (REDHOUSE_PART1, REDHOUSE_PART2, WIKTIONARY, FALLBACK)
        },
    }
    return MergeResult(entries=entries, phrases=phrases, holdout=holdout_rows, counts=counts)


def _clean(text: str) -> str:
    return re.sub(r"[\t\r\n]+", " ", text).strip()


def _write_tsv(path: Path, header: list[str], rows: list[list[str]]) -> None:
    lines = ["\t".join(header)] + ["\t".join(_clean(c) for c in r) for r in rows]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_build_input(result: MergeResult, sources: dict, out: Path, created: str, suffixes: Path) -> dict:
    """Writes `entries.tsv`, `phrases.tsv`, `suffixes.tsv`, `sources.json`,
    `LICENSES/` and `s5a.tsv` (read by evaluation only; the builder takes
    only the files `sources.json` names) into `out`. Returns the pack
    `sources.json` content."""
    out.mkdir(parents=True, exist_ok=True)
    catalog = {s["id"]: s for s in sources["sources"]}
    used = sorted({s for e in result.entries + result.phrases for s in e.source_ids},
                  key=lambda s: (TIER[s], s))
    missing = [s for s in used if s not in catalog]
    if missing:
        raise SystemExit(f"sources.json has no record for {missing}")
    index = {s: i for i, s in enumerate(used)}

    def row(e: Entry, first: str) -> list[str]:
        return [
            first, e.latin, e.latin_scholarly, e.pos, e.origin, e.harmony, str(e.freq),
            ",".join(m.replace(",", " ") for m in e.modern), e.gloss.replace(",", ";"),
            ",".join(str(index[s]) for s in e.source_ids),
            "1" if e.safe_replace else "0", "1" if e.unverified else "0",
        ]

    order = lambda e: (" ".join(match_key(w) for w in e.key.split()), e.key, latin_fold(e.latin), e.latin)  # noqa: E731
    _write_tsv(out / "entries.tsv", ENTRY_COLUMNS, [row(e, e.key) for e in sorted(result.entries, key=order)])
    _write_tsv(out / "phrases.tsv", ["words"] + ENTRY_COLUMNS[1:], [row(e, e.key) for e in sorted(result.phrases, key=order)])
    shutil.copyfile(suffixes, out / "suffixes.tsv")
    _write_tsv(out / "s5a.tsv", ["arabic", "latin", "latin_scholarly", "page"],
               [[r["arabic"], r["latin"], r.get("latin_scholarly", ""), r.get("page", "")] for r in result.holdout])

    share_alike = WIKTIONARY in used
    licence = "CC-BY-SA-4.0" if share_alike else "public-domain"
    lic_dir = out / "LICENSES"
    if lic_dir.exists():
        shutil.rmtree(lic_dir)
    lic_dir.mkdir()
    lines = ["Ottoman lexicon pack (ota_lex_v1): sources and licences", ""]
    attributions = []
    for s in used:
        rec = catalog[s]
        lines += [f"- {rec['title']}", f"  licence: {rec['license']}", f"  url: {rec['url']}",
                  f"  sha256: {rec['sha256']}"]
        if rec.get("attribution"):
            lines.append(f"  attribution: {rec['attribution']}")
            attributions.append(rec["attribution"])
        lines.append("")
    lines += ["Suffix table and spelling rules: OkumaHane contributors, GPL-3.0.", ""]
    (lic_dir / "SOURCES.txt").write_text("\n".join(lines), encoding="utf-8")
    extra = ["LICENSES/SOURCES.txt"]
    if share_alike:
        (lic_dir / "CC-BY-SA-4.0.txt").write_text(
            "This pack contains data adapted from Vikisözlük (tr.wiktionary.org) and is\n"
            "licensed under the Creative Commons Attribution-ShareAlike 4.0 International\n"
            "License: https://creativecommons.org/licenses/by-sa/4.0/legalcode\n\n"
            + "\n".join(attributions) + "\n",
            encoding="utf-8",
        )
        extra.append("LICENSES/CC-BY-SA-4.0.txt")
    redhouse_note = (
        "Redhouse, A Turkish and English Lexicon (1890): public domain."
        if REDHOUSE_PART1 in used or REDHOUSE_PART2 in used else ""
    )
    attribution = " ".join(a for a in [*attributions, redhouse_note] if a)
    pack = {
        "version": "1.0.0",
        "created": created,
        "license": licence,
        "attribution": attribution or "Public-domain sources; see LICENSES/SOURCES.txt.",
        "sources": [
            {"name": catalog[s]["title"], "license": catalog[s]["license"],
             "url": catalog[s]["url"], "sha256": catalog[s]["sha256"]}
            for s in used
        ],
        "extraFiles": sorted(extra),
    }
    (out / "sources.json").write_text(json.dumps(pack, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                                      encoding="utf-8")
    (out / "merge_counts.json").write_text(json.dumps(result.counts, indent=2, sort_keys=True) + "\n",
                                           encoding="utf-8")
    return pack


def _read(path: str | None) -> list[dict]:
    if not path:
        return []
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--redhouse")
    p.add_argument("--wiktionary")
    p.add_argument("--fallback")
    p.add_argument("--latoc-freq")
    p.add_argument("--o2t")
    p.add_argument("--kamus")
    p.add_argument("--redhouse-unverified", action="store_true")
    p.add_argument("--holdout-seed", type=int, default=24)
    p.add_argument("--holdout", type=int, default=2000)
    p.add_argument("--holdout-source", choices=["redhouse", "wiktionary"], default="redhouse")
    p.add_argument("--created", default="1970-01-01")
    p.add_argument("--sources", default=str(TOOLS / "sources.json"))
    p.add_argument("--suffixes", default=str(TOOLS / "suffixes.tsv"))
    p.add_argument("--out", required=True)
    a = p.parse_args(argv)
    o2t: dict[str, list[str]] = {}
    for r in _read(a.o2t):
        o2t.setdefault(r["latin"], []).append(r["modern"])
    result = merge(
        redhouse=_read(a.redhouse),
        wiktionary=_read(a.wiktionary),
        fallback=_read(a.fallback),
        latin_counts={r["latin"]: int(r["count"]) for r in _read(a.latoc_freq)},
        o2t=o2t,
        kamus={r["arabic"]: r["definition"] for r in _read(a.kamus)},
        holdout=a.holdout,
        seed=a.holdout_seed,
        redhouse_unverified=a.redhouse_unverified,
        holdout_source=a.holdout_source,
    )
    sources = json.loads(Path(a.sources).read_text(encoding="utf-8"))
    write_build_input(result, sources, Path(a.out), a.created, Path(a.suffixes))
    print(json.dumps(result.counts, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
