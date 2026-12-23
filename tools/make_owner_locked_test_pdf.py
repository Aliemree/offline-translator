#!/usr/bin/env python3
"""Writes a one-page synthetic PDF encrypted with an owner password only (AES-256).

The user password is empty, so readers open it without asking; the owner password and the
permissions (print only, no copy) restrict editing and copying, as in many published books.
Page: A4 (595 x 842 pt), Helvetica 16 pt, one text line at (56, 770) in PDF user space
(origin bottom-left).

Usage: python3 tools/make_owner_locked_test_pdf.py [output]
Requires: pip install reportlab pypdf cryptography
"""
import io
import sys

from pypdf import PdfReader, PdfWriter
from pypdf.constants import UserAccessPermissions
from reportlab import rl_config
from reportlab.pdfgen import canvas

OUTPUT = "app/src/androidTest/assets/library/owner-locked.pdf"
TEXT = "The lock only guards the owner. Readers open it freely."


def main() -> None:
    out = sys.argv[1] if len(sys.argv) > 1 else OUTPUT
    # Invariant mode drops the creation date and random file id from the unencrypted source.
    rl_config.invariant = 1
    buffer = io.BytesIO()
    pdf = canvas.Canvas(buffer, pagesize=(595, 842))
    pdf.setFont("Helvetica", 16)
    pdf.drawString(56, 770, TEXT)
    pdf.showPage()
    pdf.save()

    writer = PdfWriter(clone_from=PdfReader(io.BytesIO(buffer.getvalue())))
    writer.encrypt(
        user_password="",
        owner_password="owner-test",
        algorithm="AES-256",
        permissions_flag=UserAccessPermissions.PRINT,
    )
    with open(out, "wb") as f:
        writer.write(f)


if __name__ == "__main__":
    main()
