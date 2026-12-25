#!/bin/bash
# Builds docs/KULLANIM.pdf from docs/KULLANIM.md with headless Chrome (local files only).
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
chrome="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
html="$root/docs/KULLANIM.html"
trap 'rm -f "$html"' EXIT
python3 "$root/tools/docs/md2html.py" "$root/docs/KULLANIM.md" "$html" "$root/tools/docs/kullanim.css"
"$chrome" --headless --disable-gpu --no-first-run --no-default-browser-check \
  --disable-background-networking --disable-sync --disable-extensions \
  --user-data-dir="$(mktemp -d)" \
  --no-pdf-header-footer --print-to-pdf="$root/docs/KULLANIM.pdf" "file://$html" 2>/dev/null
size=$(stat -f %z "$root/docs/KULLANIM.pdf" 2>/dev/null || stat -c %s "$root/docs/KULLANIM.pdf")
if [ "$size" -gt 15728640 ]; then
  echo "KULLANIM.pdf is larger than 15 MB ($size bytes)" >&2
  exit 1
fi
echo "docs/KULLANIM.pdf $size bytes"
