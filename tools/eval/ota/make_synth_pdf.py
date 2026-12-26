#!/usr/bin/env python3
"""Four synthetic Ottoman PDFs for reader tests and tours.

Usage: make_synth_pdf.py --out DIR [--font FILE] [--font-dir DIR] [--pages N] [--texts FILE]

- ota_digital.pdf: text layer drawn with an embedded TrueType subset, each
  line one string in visual order as PDF writers store right-to-left text.
  The ToUnicode map gives base letters (lam-alef gives two), so an extractor
  that puts right-to-left runs back into logical order (MuPDF, pypdf)
  returns the ground truth letters.
- ota_visual_forms.pdf: the same pages with the ToUnicode map giving the
  drawn presentation forms (U+FB50-U+FEFF) instead of base letters, as from
  a writer that shapes text itself.
- ota_broken_tounicode.pdf: ota_digital.pdf with every ToUnicode destination
  moved into the Private Use Area (U+E000 upwards), so text extraction gives
  no Arabic letters.
- ota_scanned.pdf: the same pages as images only, without a text layer.

Next to them: <name>.gt.txt (logical ground truth, pages separated by a form
feed) and manifest.json (label "synthetic", font, text sources). The page
text is the first lines of texts_pd_ota.txt, or of --texts in the same format. The font is the first printed
font of fonts.json that passes the Ottoman glyph check, or --font. Output is
byte-identical for the same arguments.
"""

import argparse
import hashlib
import io
import json
import random
import re
import sys
import unicodedata
from pathlib import Path

from PIL import Image, ImageDraw
from pypdf import PdfReader, PdfWriter
from reportlab.lib.utils import ImageReader
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

import make_synth
import ota_shaping

PAGE_W, PAGE_H = 420.0, 595.0  # A5 in points
MARGIN = 36.0
FONT_SIZE = 15.0
LEADING = 26.0
SCAN_DPI = 150
FONT_NAME = "OtaSynth"
PDF_NAMES = ("ota_digital.pdf", "ota_visual_forms.pdf", "ota_broken_tounicode.pdf", "ota_scanned.pdf")


def fit(lines, width_of):
    """Lines that fit the text width, keeping order."""
    return [t for t in lines if width_of(ota_shaping.shape_visual(t)) <= PAGE_W - 2 * MARGIN]


def write_visual(path, pages):
    pdf = canvas.Canvas(str(path), pagesize=(PAGE_W, PAGE_H), invariant=1)
    pdf.setTitle("OkumaHane synthetic Ottoman text, visual forms")
    for rows in pages:
        pdf.setFont(FONT_NAME, FONT_SIZE)
        y = PAGE_H - MARGIN - FONT_SIZE
        for text in rows:
            pdf.drawRightString(PAGE_W - MARGIN, y, ota_shaping.shape_visual(text))
            y -= LEADING
        pdf.showPage()
    pdf.save()


def write_digital(visual, path):
    """Copies the visual-order PDF with a ToUnicode map from each glyph to its base letters."""
    _rewrite_tounicode(visual, path, _base_letters)


def _base_letters(dest):
    """UTF-16BE hex of `dest` with each presentation form replaced by its base letters."""
    text = bytes.fromhex(dest.decode()).decode("utf-16-be")
    out = "".join(
        unicodedata.normalize("NFKC", ch) if any(ord(ch) in r for r in ota_shaping.PRESENTATION_RANGES) else ch
        for ch in text
    )
    return out.encode("utf-16-be").hex().upper().encode()


_PAIR = re.compile(rb"<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>")


def _remap_cmap(cmap, remap):
    """CMap text with every non-null bfchar destination passed through `remap`
    (upper-case hex in, hex out). Entry counts do not change."""
    if b"beginbfrange" in cmap:
        raise make_synth.SynthError("ToUnicode with bfrange entries is not handled")

    def one(m):
        dest = m.group(2).upper()
        if int(dest, 16) == 0:
            return m.group(0)
        return b"<" + m.group(1) + b"> <" + remap(dest) + b">"

    return re.sub(rb"beginbfchar.*?endbfchar", lambda block: _PAIR.sub(one, block.group(0)), cmap, flags=re.S)


def _rewrite_tounicode(source, path, remap):
    """Writes `source` to `path` with each ToUnicode destination passed through `remap`."""
    writer = PdfWriter(clone_from=PdfReader(str(source)))
    done = set()
    for page in writer.pages:
        fonts = page["/Resources"].get_object().get("/Font")
        if fonts is None:
            continue
        for ref in fonts.get_object().values():
            font = ref.get_object()
            if "/ToUnicode" not in font:
                continue
            stream = font["/ToUnicode"].get_object()
            ref = stream.indirect_reference
            key = ref.idnum if ref is not None else id(stream)
            if key in done:
                continue
            done.add(key)
            stream.set_data(_remap_cmap(stream.get_data(), remap))
    buffer = io.BytesIO()
    writer.write(buffer)
    Path(path).write_bytes(buffer.getvalue())


def write_broken(digital, path):
    """Copies `digital` with each ToUnicode destination moved to a PUA code point.

    Destinations are numbered in order of first appearance across the file, so
    one destination keeps one PUA code point in every font subset.
    """
    assigned = {}

    def pua(dest):
        if dest not in assigned:
            assigned[dest] = 0xE000 + len(assigned)
        return b"%04X" % assigned[dest]

    _rewrite_tounicode(digital, path, pua)
    return len(assigned)


def write_scanned(path, pages, prepared, seed):
    rng = random.Random(seed)
    scale = SCAN_DPI / 72.0
    size = round(FONT_SIZE * scale)
    font = make_synth.load_font(prepared, size)
    pdf = canvas.Canvas(str(path), pagesize=(PAGE_W, PAGE_H), invariant=1)
    pdf.setTitle("OkumaHane synthetic Ottoman scan")
    width, height = round(PAGE_W * scale), round(PAGE_H * scale)
    for rows in pages:
        mask = Image.new("L", (width, height), 0)
        draw = ImageDraw.Draw(mask)
        for row, text in enumerate(rows):
            visual = ota_shaping.shape_visual(text)
            left, top, right, _ = font.getbbox(visual)
            x = width - MARGIN * scale - (right - left) - left
            y = (MARGIN + row * LEADING) * scale - top
            draw.text((x, y), visual, font=font, fill=255)
        image, _ = make_synth.degrade(rng, mask, 1.0)
        # The rotation grew the canvas; cropping its centre keeps the text
        # where the digital pages draw it.
        left, top = (image.width - width) // 2, (image.height - height) // 2
        image = image.crop((left, top, left + width, top + height))
        buffer = io.BytesIO()
        image.save(buffer, "JPEG", quality=85)
        pdf.drawImage(ImageReader(io.BytesIO(buffer.getvalue())), 0, 0, PAGE_W, PAGE_H)
        pdf.showPage()
    pdf.save()


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--out", required=True)
    parser.add_argument("--font", help="local font file instead of fonts.json")
    parser.add_argument("--font-dir", default=str(make_synth.DEFAULT_FONT_DIR))
    parser.add_argument("--pages", type=int, default=3)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--texts", default=str(make_synth.TEXTS), help="text lines in the texts_pd_ota.txt format")
    return parser.parse_args(argv)


def generate(args):
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    texts = Path(args.texts)
    groups = make_synth.load_text_groups(texts)
    lines = make_synth.load_texts(texts)
    accepted, rejected = make_synth.select_fonts(
        "printed", [args.font] if args.font else None, args.font_dir, [t for _, t in lines]
    )
    for key, reason in rejected:
        print(f"font rejected: {key}: {reason}", file=sys.stderr)
    if not accepted:
        raise make_synth.SynthError("no usable printed font")
    key, prepared = accepted[0]
    pdfmetrics.registerFont(TTFont(FONT_NAME, str(prepared.path)))

    def width_of(visual):
        return pdfmetrics.stringWidth(visual, FONT_NAME, FONT_SIZE)

    per_page = int((PAGE_H - 2 * MARGIN) // LEADING)
    fitting = fit([t for _, t in lines], width_of)
    pages = [fitting[p * per_page : (p + 1) * per_page] for p in range(args.pages)]
    digital = out / "ota_digital.pdf"
    write_visual(out / "ota_visual_forms.pdf", pages)
    write_digital(out / "ota_visual_forms.pdf", digital)
    mapped = write_broken(digital, out / "ota_broken_tounicode.pdf")
    write_scanned(out / "ota_scanned.pdf", pages, prepared, args.seed)
    gt = "\f".join("\n".join(rows) for rows in pages)
    names = list(PDF_NAMES)
    for name in names:
        (out / name.replace(".pdf", ".gt.txt")).write_text(gt, encoding="utf-8")
    manifest = {
        "label": "synthetic",
        "note": make_synth.NOTE,
        "generator": "tools/eval/ota/make_synth_pdf.py",
        "pdfs": {
            "ota_digital.pdf": "visual-order text layer; ToUnicode gives base letters, lam-alef as two letters",
            "ota_visual_forms.pdf": "same pages; ToUnicode gives the drawn presentation forms",
            "ota_broken_tounicode.pdf": f"ota_digital.pdf with {mapped} ToUnicode destinations moved to U+E000 upwards",
            "ota_scanned.pdf": f"same pages as {SCAN_DPI} dpi JPEG images, no text layer",
        },
        "pages": args.pages,
        "font": {"key": key, "file": prepared.source.name, "sha256": prepared.sha256},
        "texts": {
            "file": f"tools/eval/ota/{texts.name}",
            "sha256": hashlib.sha256(texts.read_bytes()).hexdigest(),
            "groups": [{"id": g["id"], "url": g["url"], "label": g["label"]} for g in groups],
        },
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def main(argv=None):
    args = parse_args(argv)
    try:
        generate(args)
    except (make_synth.SynthError, ota_shaping.ShapingError, OSError) as err:
        print(f"make_synth_pdf: {err}", file=sys.stderr)
        return 2
    print(f"{len(PDF_NAMES)} PDFs, {args.pages} pages each -> {args.out} ({make_synth.NOTE})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
