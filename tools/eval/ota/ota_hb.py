"""HarfBuzz-shaped drawing for the synthetic Rika set.

Ruqaa fonts such as Aref Ruqaa build their letters through contextual GSUB
rules and place dots and joins through GPOS; they have no glyph per
presentation form, so the presentation-form shaper in ota_shaping.py cannot
draw them. Here HarfBuzz shapes each bidi run of a line and every glyph is
drawn at the position HarfBuzz gives it. Pillow draws a glyph by its index
through a copy of the font whose cmap maps U+E000 + glyph index to each
glyph; the copy stays in a cache folder and is not distributed.
"""

import hashlib
import unicodedata
from pathlib import Path

import uharfbuzz as hb
from PIL import ImageFont

import ota_shaping

PUA = 0xE000
MAX_GLYPHS = 0xF900 - PUA


def prepare(path, letters, lines, cache_dir):
    """Checks `path` against the Ottoman `letters` and every character of
    `lines`; returns a PreparedFont whose cmap also reaches each glyph by index."""
    from fontTools.ttLib import TTFont

    path = Path(path)
    font = TTFont(str(path), recalcTimestamp=False)
    cmap = font.getBestCmap()
    absent = [ch for ch in letters if ord(ch) not in cmap]
    if absent:
        raise ota_shaping.FontRejected(f"{path.name}: no glyph for {' '.join(absent)}")
    chars = sorted(
        {c for line in lines for c in line if not c.isspace() and unicodedata.category(c) != "Cf"}
    )
    missing = [c for c in chars if ord(c) not in cmap]
    if missing:
        listed = " ".join(f"U+{ord(c):04X}" for c in missing[:20])
        raise ota_shaping.FontRejected(f"{path.name}: no glyph for {listed}")
    order = font.getGlyphOrder()
    if len(order) > MAX_GLYPHS:
        raise ota_shaping.FontRejected(f"{path.name}: {len(order)} glyphs do not fit the Private Use Area")
    by_index = {PUA + i: name for i, name in enumerate(order)}
    tables = [t for t in font["cmap"].tables if t.isUnicode() and t.format in (4, 12)]
    if not tables:
        raise ota_shaping.FontRejected(f"{path.name}: no format 4 or 12 Unicode cmap")
    for table in tables:
        table.cmap.update(by_index)
    sha = hashlib.sha256(path.read_bytes()).hexdigest()
    family = f"OkumaHane Synth HB {sha[:8]}"
    for record in font["name"].names:
        if record.nameID in (1, 4, 16):
            record.string = family
        elif record.nameID == 6:
            record.string = family.replace(" ", "")
    cache_dir = Path(cache_dir)
    cache_dir.mkdir(parents=True, exist_ok=True)
    out = cache_dir / f"{path.stem}-hb-{sha[:12]}.ttf"
    font.save(str(out))
    return ota_shaping.PreparedFont(out, path, sha, 0, "harfbuzz")


class ShapedFont:
    """A font at one pixel size that draws logical lines shaped by HarfBuzz.

    `getbbox` and `draw` take the logical line and follow Pillow's default
    anchor: the point given is the left end of the ascender line.
    """

    def __init__(self, prepared, size):
        self.pil = ImageFont.truetype(str(prepared.path), size, layout_engine=ImageFont.Layout.BASIC)
        face = hb.Face(prepared.source.read_bytes())
        self.hb = hb.Font(face)
        self.scale = size / face.upem
        self.ascent = self.pil.getmetrics()[0]

    def _glyphs(self, line):
        """(x, y, glyph index) in pixels from the line start on the baseline, y up."""
        out, pen = [], 0
        for text, number in ota_shaping.bidi_runs(line):
            buf = hb.Buffer()
            buf.add_str(text)
            buf.guess_segment_properties()
            buf.direction = "ltr" if number else "rtl"
            hb.shape(self.hb, buf, {})
            for info, pos in zip(buf.glyph_infos, buf.glyph_positions):
                if info.codepoint == 0:
                    raise ota_shaping.ShapingError(f"no glyph for a character of {text!r}")
                out.append(((pen + pos.x_offset) * self.scale, pos.y_offset * self.scale, info.codepoint))
                pen += pos.x_advance
        return out

    def getbbox(self, line):
        boxes = []
        for x, y, gid in self._glyphs(line):
            left, top, right, bottom = self.pil.getbbox(chr(PUA + gid), anchor="ls")
            if right > left and bottom > top:
                dx, dy = x, self.ascent - y
                boxes.append((left + dx, top + dy, right + dx, bottom + dy))
        if not boxes:
            return (0, 0, 0, 0)
        return (
            int(min(b[0] for b in boxes)),
            int(min(b[1] for b in boxes)),
            int(max(b[2] for b in boxes)) + 1,
            int(max(b[3] for b in boxes)) + 1,
        )

    def draw(self, draw, xy, line, fill):
        x0, y0 = xy
        for x, y, gid in self._glyphs(line):
            draw.text((x0 + x, y0 + self.ascent - y), chr(PUA + gid), font=self.pil, fill=fill, anchor="ls")
