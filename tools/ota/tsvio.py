"""Plain tab-separated files for the Ottoman lexicon tools.

No quoting: a tab or line break inside a field becomes one space on write,
so a field never spans columns or lines. Reading refuses a row with fewer
or more columns than the header and names the file and line.
"""

from __future__ import annotations

import re
from pathlib import Path


def clean(text: str) -> str:
    """`text` as one TSV field: tabs and line breaks as one space, trimmed."""
    return re.sub(r"[\t\r\n]+", " ", str(text)).strip()


def write_tsv(path, header: list[str], rows: list[list[str]]) -> None:
    lines = ["\t".join(header)] + ["\t".join(clean(c) for c in r) for r in rows]
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write("\n".join(lines) + "\n")


def read_tsv(path) -> list[dict]:
    """Rows of a header-first TSV file as dicts. Blank lines are skipped.
    Raises `ValueError` naming `path:line` when a row's column count differs
    from the header's."""
    text = Path(path).read_text(encoding="utf-8")
    lines = text.split("\n")
    if not lines or not lines[0].strip():
        raise ValueError(f"{path}:1: no header line")
    header = lines[0].rstrip("\r").split("\t")
    rows = []
    for n, line in enumerate(lines[1:], start=2):
        line = line.rstrip("\r")
        if not line.strip():
            continue
        cells = line.split("\t")
        if len(cells) != len(header):
            raise ValueError(f"{path}:{n}: {len(cells)} columns, header has {len(header)}")
        rows.append(dict(zip(header, cells)))
    return rows
