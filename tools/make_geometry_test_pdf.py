#!/usr/bin/env python3
"""Writes a two-page synthetic PDF whose pages the text extractor and the platform renderer may
measure differently: page 1 has a CropBox smaller than its MediaBox, page 2 is rotated by /Rotate.

Page 1: MediaBox 612 x 792 pt, CropBox [36 72 576 720], Helvetica 24 pt "GEOMETRY ONE" at (100, 600).
Page 2: MediaBox 595 x 842 pt, /Rotate 90, Helvetica 24 pt "GEOMETRY TWO" at (100, 700).
Coordinates are PDF user space (origin bottom-left of the MediaBox).

Usage: python3 tools/make_geometry_test_pdf.py [output]
Requires: pip install reportlab pypdf
"""
import io
import sys

from pypdf import PdfReader, PdfWriter
from pypdf.generic import RectangleObject
from reportlab import rl_config
from reportlab.pdfgen import canvas

OUTPUT = "app/src/androidTest/assets/library/geometry.pdf"


def main() -> None:
    out = sys.argv[1] if len(sys.argv) > 1 else OUTPUT
    # Invariant mode drops the creation date and random file id, so the output is reproducible.
    rl_config.invariant = 1
    buffer = io.BytesIO()
    pdf = canvas.Canvas(buffer, pagesize=(612, 792))
    pdf.setFont("Helvetica", 24)
    pdf.drawString(100, 600, "GEOMETRY ONE")
    pdf.showPage()
    pdf.setPageSize((595, 842))
    pdf.setFont("Helvetica", 24)
    pdf.drawString(100, 700, "GEOMETRY TWO")
    pdf.showPage()
    pdf.save()

    reader = PdfReader(io.BytesIO(buffer.getvalue()))
    writer = PdfWriter()
    for page in reader.pages:
        writer.add_page(page)
    writer.pages[0].cropbox = RectangleObject([36, 72, 576, 720])
    writer.pages[1].rotate(90)
    with open(out, "wb") as handle:
        writer.write(handle)


if __name__ == "__main__":
    main()
