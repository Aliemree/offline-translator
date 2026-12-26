#!/usr/bin/env python3
"""Synthetic Ottoman PDFs whose Arabic font has no ToUnicode map.

Usage: make_no_tounicode_pdf.py --font FILE --texts FILE --out DIR

- ota_no_tounicode.pdf: one page of Ottoman lines drawn with an embedded
  Type0 (Identity-H) font from --font, with the font's ToUnicode map
  removed. Every glyph then has no Unicode value: MuPDF extracts each one as
  U+FFFD, and the glyphs differ only by their CIDs.
- ota_no_tounicode_latin_head.pdf: three such pages, each under the running
  head "MECELLE-I AHKAM-I ADLIYYE" in Helvetica, a font with a working map.

The lines are the first text lines of --texts (texts_pd_ota.txt format,
lines starting with "#" are comments), drawn left to right without shaping;
the files test text extraction, not rendering. Needs PyMuPDF and pypdf.
"""

import argparse
import io
from pathlib import Path

import fitz
from pypdf import PdfReader, PdfWriter
from pypdf.generic import NameObject

HEAD = "MECELLE-I AHKAM-I ADLIYYE"
LINES_PER_PAGE = 8


def load_lines(texts):
    lines = []
    for raw in Path(texts).read_text(encoding="utf-8").splitlines():
        if not raw.strip() or raw.startswith("#"):
            continue
        lines.append(raw.strip())
    return lines


def draw(font, lines, pages, head):
    doc = fitz.open()
    for p in range(pages):
        page = doc.new_page(width=595, height=842)
        if head:
            page.insert_text((72, 60), HEAD, fontname="helv", fontsize=11)
        rows = lines[p * LINES_PER_PAGE : (p + 1) * LINES_PER_PAGE]
        for row, text in enumerate(rows):
            page.insert_text((72, 140 + row * 28), text, fontname="ota", fontfile=str(font), fontsize=16)
    doc.subset_fonts()
    return doc.tobytes(garbage=3, deflate=True)


def without_tounicode(data):
    """Removes the ToUnicode map of every Type0 font."""
    writer = PdfWriter(clone_from=PdfReader(io.BytesIO(data)))
    removed = 0
    for page in writer.pages:
        fonts = page["/Resources"].get_object().get("/Font")
        for ref in fonts.get_object().values() if fonts is not None else []:
            font = ref.get_object()
            if font.get("/Subtype") == "/Type0" and "/ToUnicode" in font:
                del font[NameObject("/ToUnicode")]
                removed += 1
    if removed == 0:
        raise SystemExit("no Type0 font with a ToUnicode map")
    buffer = io.BytesIO()
    writer.write(buffer)
    return buffer.getvalue()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--font", required=True)
    parser.add_argument("--texts", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args(argv)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    lines = load_lines(args.texts)
    (out / "ota_no_tounicode.pdf").write_bytes(without_tounicode(draw(args.font, lines, 1, head=False)))
    (out / "ota_no_tounicode_latin_head.pdf").write_bytes(without_tounicode(draw(args.font, lines, 3, head=True)))


if __name__ == "__main__":
    main()
