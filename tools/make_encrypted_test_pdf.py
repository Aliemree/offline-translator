#!/usr/bin/env python3
"""Writes a one-page synthetic PDF encrypted with the user password "test".

Usage: python3 tools/make_encrypted_test_pdf.py [output]
Requires: pip install pypdf cryptography
"""
import sys

from pypdf import PdfWriter

OUTPUT = "app/src/androidTest/assets/library/encrypted.pdf"


def main() -> None:
    out = sys.argv[1] if len(sys.argv) > 1 else OUTPUT
    writer = PdfWriter()
    writer.add_blank_page(width=595, height=842)
    writer.encrypt(user_password="test", owner_password="owner-test", algorithm="AES-256")
    with open(out, "wb") as f:
        writer.write(f)


if __name__ == "__main__":
    main()
