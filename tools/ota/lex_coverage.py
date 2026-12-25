"""Token coverage of an Ottoman lexicon build input on Arabic-script text.

Usage: lex_coverage.py --lex DIR [--top 80] TEXT...

`DIR` is a `merge_sources.py` output (its `entries.tsv` is read). Every
Arabic-script word of the texts is keyed as the pack keys it
(`merge_sources.match_key`) and counted as covered when an entry has that
key exactly. This is a lower bound of what the app finds: suffix analysis
and the izafet / alef fallbacks of `Lexicon::lookup` are not applied.

Prints JSON: tokens, covered tokens, types, covered types, and the `--top`
most frequent covered and uncovered types with their counts and the
readings the pack gives, for a by-eye check of the frequent words.
"""

from __future__ import annotations

import argparse
import collections
import json
import re
import sys
from pathlib import Path

from merge_sources import match_key
from tsvio import read_tsv

# Arabic-script letters, harakat and joiners; punctuation (، ؛ ؟ ۔) and
# digits split words.
WORD = re.compile(r"[\u0621-\u065F\u0670-\u06D3\u06D5-\u06ED\u06FA-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF\u200C\u200D]+")
LETTER = re.compile(r"[\u0621-\u064A\u0671-\u06D3\u06D5\uFB50-\uFDFF\uFE70-\uFEFF]")


def words(text: str) -> list[str]:
    """Arabic-script words of `text` that hold at least one letter."""
    return [w for w in WORD.findall(text) if LETTER.search(w)]


def coverage(entries: list[dict], texts: list[str], top: int) -> dict:
    readings: dict[str, list[str]] = collections.defaultdict(list)
    for e in entries:
        readings[match_key(e["key"])].append(f"{e['latin']} = {e['modern']}" if e["modern"] else e["latin"])
    counts = collections.Counter(match_key(w) for t in texts for w in words(t))
    counts.pop("", None)
    covered = {k: n for k, n in counts.items() if k in readings}
    tokens = sum(counts.values())
    return {
        "tokens": tokens,
        "coveredTokens": sum(covered.values()),
        "types": len(counts),
        "coveredTypes": len(covered),
        "topCovered": [[k, n, readings[k]] for k, n in sorted(covered.items(), key=lambda x: (-x[1], x[0]))[:top]],
        "topUncovered": [[k, n] for k, n in sorted(counts.items(), key=lambda x: (-x[1], x[0])) if k not in readings][:top],
    }


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--lex", required=True)
    p.add_argument("--top", type=int, default=80)
    p.add_argument("texts", nargs="+")
    a = p.parse_args(argv)
    entries = read_tsv(Path(a.lex) / "entries.tsv")
    texts = [Path(t).read_text(encoding="utf-8") for t in a.texts]
    print(json.dumps(coverage(entries, texts, a.top), ensure_ascii=False, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
