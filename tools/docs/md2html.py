#!/usr/bin/env python3
"""Convert the user-guide Markdown subset to a standalone HTML page.

Supported: headings (#, ##, ###), paragraphs, numbered lists (keeping their first
number) and bulleted lists,
**bold**, images on their own line, and pipe tables. An image path must be
relative and stay inside the guide's folder (no scheme, no leading slash, no
"..", no percent-encoding), so printing the page never reads a remote or outside file. Every other character is
HTML-escaped and kept as plain text, so unsupported syntax never turns into
markup (no links, raw HTML, quotes or code blocks). Standard library only.

Usage: md2html.py <input.md> <output.html> [stylesheet.css]
"""

import html
import re
import sys

_HEADING = re.compile(r"^(#{1,3})\s+(.*)$")
_OL = re.compile(r"^(\d+)\.\s+(.*)$")
_UL = re.compile(r"^[-*]\s+(.*)$")
_IMAGE = re.compile(r"^!\[([^\]]*)\]\(([^)\s]+)\)$")
_TABLE_SEP = re.compile(r"^\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?$")
_BOLD = re.compile(r"\*\*(.+?)\*\*")


def _image_src(src):
    """Return ``src`` when it is a relative path under the guide's folder, else raise ValueError."""
    parts = src.split("/")
    # A "%" is refused outright: a browser decodes "%2e%2e" to "..", which would
    # step outside the guide folder past the literal segment check below.
    if ":" in src or src.startswith("/") or "\\" in src or "%" in src or ".." in parts:
        raise ValueError("image path must be relative and under the guide folder: %r" % src)
    return src


def _inline(text):
    return _BOLD.sub(r"<strong>\1</strong>", html.escape(text, quote=False))


def _cells(line):
    stripped = line.strip()
    if stripped.startswith("|"):
        stripped = stripped[1:]
    if stripped.endswith("|"):
        stripped = stripped[:-1]
    return [c.strip() for c in stripped.split("|")]


def _is_table_start(lines, i):
    return (
        lines[i].strip().startswith("|")
        and i + 1 < len(lines)
        and _TABLE_SEP.match(lines[i + 1].strip()) is not None
    )


def convert(md):
    """Return the HTML body for the Markdown subset in ``md``."""
    lines = md.replace("\r\n", "\n").split("\n")
    out = []
    i = 0
    while i < len(lines):
        line = lines[i].strip()
        if not line:
            i += 1
            continue
        m = _HEADING.match(line)
        if m:
            level = len(m.group(1))
            out.append("<h%d>%s</h%d>" % (level, _inline(m.group(2).strip()), level))
            i += 1
            continue
        m = _IMAGE.match(line)
        if m:
            out.append(
                '<figure><img src="%s" alt="%s"></figure>'
                % (html.escape(_image_src(m.group(2))), html.escape(m.group(1)))
            )
            i += 1
            continue
        if _is_table_start(lines, i):
            head = _cells(lines[i])
            i += 2
            rows = []
            while i < len(lines) and lines[i].strip().startswith("|"):
                rows.append(_cells(lines[i]))
                i += 1
            parts = ["<table>", "<thead><tr>"]
            parts += ["<th>%s</th>" % _inline(c) for c in head]
            parts.append("</tr></thead>")
            parts.append("<tbody>")
            for row in rows:
                parts.append("<tr>" + "".join("<td>%s</td>" % _inline(c) for c in row) + "</tr>")
            parts.append("</tbody>")
            parts.append("</table>")
            out.append("\n".join(parts))
            continue
        for pattern, tag in ((_OL, "ol"), (_UL, "ul")):
            if pattern.match(line):
                items = []
                while i < len(lines) and pattern.match(lines[i].strip()):
                    items.append("<li>%s</li>" % _inline(pattern.match(lines[i].strip()).group(pattern.groups)))
                    i += 1
                opening = tag
                if tag == "ol":
                    # A list split by an image keeps counting from its first written number.
                    first = int(_OL.match(line).group(1))
                    if first != 1:
                        opening = 'ol start="%d"' % first
                out.append("<%s>\n%s\n</%s>" % (opening, "\n".join(items), tag))
                break
        else:
            para = []
            while i < len(lines):
                cur = lines[i].strip()
                if (
                    not cur
                    or _HEADING.match(cur)
                    or _IMAGE.match(cur)
                    or _OL.match(cur)
                    or _UL.match(cur)
                    or _is_table_start(lines, i)
                ):
                    break
                para.append(_inline(cur))
                i += 1
            out.append("<p>%s</p>" % "\n".join(para))
    return "\n".join(out) + "\n"


def page(body, title, css=""):
    """Wrap ``body`` in a standalone Turkish HTML document with inline CSS."""
    return (
        '<!doctype html>\n<html lang="tr">\n<head>\n<meta charset="utf-8">\n'
        "<title>%s</title>\n<style>\n%s</style>\n</head>\n<body>\n%s</body>\n</html>\n"
        % (html.escape(title), css, body)
    )


def main(argv):
    if len(argv) not in (2, 3):
        sys.stderr.write("usage: md2html.py <input.md> <output.html> [style.css]\n")
        return 2
    with open(argv[0], encoding="utf-8") as f:
        md = f.read()
    css = ""
    if len(argv) == 3:
        with open(argv[2], encoding="utf-8") as f:
            css = f.read()
    title = "OkumaHane"
    m = re.search(r"^#\s+(.*)$", md, re.MULTILINE)
    if m:
        title = m.group(1).strip()
    with open(argv[1], "w", encoding="utf-8") as f:
        f.write(page(convert(md), title, css))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
