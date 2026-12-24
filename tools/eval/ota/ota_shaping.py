"""Deterministic Arabic-script shaping for the synthetic Ottoman generators.

`shape_visual` turns a logical Ottoman line into the string a left-to-right
renderer without a shaping engine must draw: every joining letter becomes
its contextual presentation form (U+FB50-U+FDFF, U+FE70-U+FEFF), lam-alef
becomes its ligature, and the line is put in visual order (clusters reversed,
digit runs kept left to right, paired brackets mirrored). A joining letter
without a presentation form raises `ShapingError`, so no line is ever drawn
with unjoined letters.

Not modelled: OpenType ligatures other than lam-alef, contextual alternates,
kerning and mark positioning. Synthetic recognition scores are therefore
optimistic.

`prepare_font` checks that a font can draw every presentation form the
shaper emits. Forms missing from the font's cmap are taken from its GSUB
isol/init/medi/fina single substitutions and lam-alef ligatures and added
to a renamed copy in a cache folder; a form that cannot be found rejects
the font.
"""

import hashlib
import unicodedata
from dataclasses import dataclass
from pathlib import Path

HERE = Path(__file__).resolve().parent
JOINING_TABLE = HERE / "arabic_joining.tsv"

OTTOMAN_LETTERS = "ڭۋپچژگ"
LAM = 0x0644
ALEFS = (0x0622, 0x0623, 0x0625, 0x0627)
PRESENTATION_RANGES = (range(0xFB50, 0xFE00), range(0xFE70, 0xFF00))
TAGS = {"<isolated>": "isol", "<initial>": "init", "<medial>": "medi", "<final>": "fina"}
# Format characters that only steer joining and are not drawn.
INVISIBLE = {0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF}
MIRROR = {"(": ")", ")": "(", "[": "]", "]": "[", "{": "}", "}": "{", "«": "»", "»": "«", "<": ">", ">": "<"}


class ShapingError(ValueError):
    """A line contains a joining letter the shaper cannot draw joined."""


class FontRejected(ValueError):
    """A font cannot draw the Ottoman letters or an emitted presentation form."""


def _load_joining():
    table = {}
    for row in JOINING_TABLE.read_text(encoding="utf-8").splitlines():
        if not row or row.startswith("#"):
            continue
        cp, kind = row.split("\t")
        table[int(cp, 16)] = kind
    return table


def _load_forms():
    """(letter, form) -> presentation code point, and lam-alef ligatures."""
    forms, ligatures = {}, {}
    for block in PRESENTATION_RANGES:
        for cp in block:
            parts = unicodedata.decomposition(chr(cp)).split()
            if not parts or parts[0] not in TAGS:
                continue
            form = TAGS[parts[0]]
            letters = [int(p, 16) for p in parts[1:]]
            if len(letters) == 1:
                forms.setdefault((letters[0], form), cp)
            elif len(letters) == 2 and letters[0] == LAM and letters[1] in ALEFS:
                ligatures.setdefault((letters[1], form), cp)
    return forms, ligatures


JOINING = _load_joining()
FORMS, LAM_ALEF = _load_forms()


def joining_type(cp):
    kind = JOINING.get(cp)
    if kind is not None:
        return kind
    if unicodedata.category(chr(cp)) in ("Mn", "Me", "Cf"):
        return "T"
    if unicodedata.name(chr(cp), "").startswith("ARABIC LETTER"):
        raise ShapingError(f"U+{cp:04X} has no joining type in {JOINING_TABLE.name}")
    return "U"


def forms_of(cp):
    """Presentation forms of one letter, including lam-alef forms for lam and alefs."""
    out = {v for (letter, _), v in FORMS.items() if letter == cp}
    if cp == LAM:
        out.update(LAM_ALEF.values())
    out.update(v for (alef, _), v in LAM_ALEF.items() if alef == cp)
    return out


def _clusters(line):
    """Logical clusters: [cp, marks] with joining resolved to a presentation form."""
    cps = [ord(c) for c in line]
    kinds = [joining_type(cp) for cp in cps]
    bases = [i for i, k in enumerate(kinds) if k != "T"]
    clusters = []
    marks_of = {}
    for i, k in enumerate(kinds):
        if k == "T" and cps[i] not in INVISIBLE:
            owner = max((b for b in bases if b < i), default=None)
            marks_of.setdefault(owner, []).append(cps[i])
    skip = set()
    for pos, i in enumerate(bases):
        if i in skip:
            continue
        cp, kind = cps[i], kinds[i]
        prev_kind = kinds[bases[pos - 1]] if pos > 0 else "U"
        nxt = bases[pos + 1] if pos + 1 < len(bases) else None
        joins_prev = kind in "RDC" and prev_kind in "DLC"
        marks = list(marks_of.get(i, []))
        if cp == LAM and nxt is not None and cps[nxt] in ALEFS:
            form = "fina" if joins_prev else "isol"
            clusters.append((LAM_ALEF[(cps[nxt], form)], marks + marks_of.get(nxt, [])))
            skip.add(nxt)
            continue
        if cp in INVISIBLE:
            continue
        next_kind = kinds[nxt] if nxt is not None else "U"
        joins_next = kind in "DLC" and next_kind in "RDC"
        if kind in "RD":
            form = {(False, False): "isol", (False, True): "init", (True, True): "medi", (True, False): "fina"}[
                (joins_prev, joins_next)
            ]
            shaped = FORMS.get((cp, form))
            if shaped is None:
                raise ShapingError(f"U+{cp:04X} has no {form} presentation form")
            clusters.append((shaped, marks))
        else:
            clusters.append((cp, marks))
    if None in marks_of:
        clusters.insert(0, (None, marks_of[None]))
    return clusters


def _is_digit(cp):
    return cp is not None and unicodedata.category(chr(cp)) == "Nd"


def shape_visual(line):
    """The left-to-right drawing string for one logical line."""
    clusters = _clusters(line)
    runs, i = [], 0
    while i < len(clusters):
        j = i
        if _is_digit(clusters[i][0]):
            while j + 1 < len(clusters) and _is_digit(clusters[j + 1][0]):
                j += 1
        runs.append(clusters[i : j + 1])
        i = j + 1
    out = []
    for run in reversed(runs):
        for cp, marks in run:
            if cp is not None:
                ch = chr(cp)
                out.append(MIRROR.get(ch, ch))
            out.extend(chr(m) for m in marks)
    return "".join(out)


def emitted_forms(lines):
    """Presentation forms the shaper emits for `lines`."""
    found = set()
    for line in lines:
        for ch in shape_visual(line):
            if any(ord(ch) in block for block in PRESENTATION_RANGES):
                found.add(ord(ch))
    return found


def ottoman_forms():
    out = set()
    for ch in OTTOMAN_LETTERS:
        out.update(v for (letter, _), v in FORMS.items() if letter == ord(ch))
    return out


def required_codepoints(lines):
    """Code points a font must draw: every non-space character the shaped
    lines contain plus every presentation form of the Ottoman letters."""
    drawn = {ord(ch) for line in lines for ch in shape_visual(line) if not ch.isspace()}
    return drawn | ottoman_forms()


@dataclass
class PreparedFont:
    path: Path
    source: Path
    sha256: str
    patched: int


def _single_subst(font, tag):
    """Glyph -> glyph for the single substitutions under feature `tag`."""
    if "GSUB" not in font:
        return {}
    table = font["GSUB"].table
    if table.FeatureList is None or table.LookupList is None:
        return {}
    indices = []
    for rec in table.FeatureList.FeatureRecord:
        if rec.FeatureTag == tag:
            indices.extend(rec.Feature.LookupListIndex)
    mapping = {}
    for index in sorted(set(indices)):
        lookup = table.LookupList.Lookup[index]
        for sub in lookup.SubTable:
            if lookup.LookupType == 7:
                sub = sub.ExtSubTable
            if getattr(sub, "LookupType", lookup.LookupType) == 1 and hasattr(sub, "mapping"):
                for src, dst in sub.mapping.items():
                    mapping.setdefault(src, dst)
    return mapping


def _ligatures(font):
    """(first glyph, second glyph) -> ligature glyph from every GSUB ligature lookup."""
    out = {}
    if "GSUB" not in font or font["GSUB"].table.LookupList is None:
        return out
    for lookup in font["GSUB"].table.LookupList.Lookup:
        for sub in lookup.SubTable:
            if lookup.LookupType == 7:
                sub = sub.ExtSubTable
            if not hasattr(sub, "ligatures"):
                continue
            for first, ligs in sub.ligatures.items():
                for lig in ligs:
                    if len(lig.Component) == 1:
                        out.setdefault((first, lig.Component[0]), lig.LigGlyph)
    return out


def _resolve(font, cmap, cp, subst, ligatures):
    parts = unicodedata.decomposition(chr(cp)).split()
    if not parts or parts[0] not in TAGS:
        return None
    form = TAGS[parts[0]]
    letters = [int(p, 16) for p in parts[1:]]
    if len(letters) == 1:
        base = cmap.get(letters[0])
        if base is None:
            return None
        if form == "isol":
            return subst["isol"].get(base, base)
        return subst[form].get(base)
    if len(letters) == 2 and letters[0] == LAM:
        lam, alef = cmap.get(LAM), cmap.get(letters[1])
        if lam is None or alef is None:
            return None
        lam_forms = [lam, subst["init"].get(lam)] if form == "isol" else [lam, subst["medi"].get(lam)]
        for first in [g for g in lam_forms if g]:
            for second in [g for g in (alef, subst["fina"].get(alef)) if g]:
                glyph = ligatures.get((first, second))
                if glyph:
                    return glyph
    return None


def prepare_font(path, needed, cache_dir):
    """Checks `path` against the Ottoman letters and the `needed` forms.

    Returns the font to draw with: the file itself when its cmap already
    covers every needed form, otherwise a renamed copy in `cache_dir` whose
    cmap gains the forms found through GSUB.
    """
    from fontTools.ttLib import TTFont

    path = Path(path)
    font = TTFont(str(path), recalcTimestamp=False)
    cmap = font.getBestCmap()
    absent = [ch for ch in OTTOMAN_LETTERS if ord(ch) not in cmap]
    if absent:
        raise FontRejected(f"{path.name}: no glyph for {' '.join(absent)}")
    wanted = sorted(set(needed) | ottoman_forms())
    missing = [cp for cp in wanted if cp not in cmap]
    sha = hashlib.sha256(path.read_bytes()).hexdigest()
    if not missing:
        return PreparedFont(path, path, sha, 0)
    subst = {tag: _single_subst(font, tag) for tag in ("isol", "init", "medi", "fina")}
    ligatures = _ligatures(font)
    added, unresolved = {}, []
    for cp in missing:
        glyph = _resolve(font, cmap, cp, subst, ligatures)
        if glyph is None:
            unresolved.append(cp)
        else:
            added[cp] = glyph
    if unresolved:
        listed = " ".join(f"U+{cp:04X}" for cp in unresolved[:20])
        more = f" and {len(unresolved) - 20} more" if len(unresolved) > 20 else ""
        raise FontRejected(f"{path.name}: no glyph for {listed}{more}")
    for table in font["cmap"].tables:
        if table.isUnicode():
            table.cmap.update(added)
    family = f"OkumaHane Synth {sha[:8]}"
    for record in font["name"].names:
        if record.nameID in (1, 4, 16):
            record.string = family
        elif record.nameID == 6:
            record.string = family.replace(" ", "")
    cache_dir = Path(cache_dir)
    cache_dir.mkdir(parents=True, exist_ok=True)
    out = cache_dir / f"{path.stem}-synth-{sha[:12]}.ttf"
    font.save(str(out))
    return PreparedFont(out, path, sha, len(added))
