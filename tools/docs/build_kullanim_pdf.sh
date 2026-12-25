#!/bin/bash
# Builds docs/KULLANIM.pdf from docs/KULLANIM.md with headless Chrome (local files only).
# Runs on macOS only: it uses the macOS Chrome binary and the Verdana system font
# (fsType 8, embeddable), so CI cannot rebuild the PDF byte for byte.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
chrome="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
html="$root/docs/KULLANIM.html"
pdf="$root/docs/KULLANIM.pdf"
profile="$(mktemp -d)"
trap 'rm -f "$html"; rm -rf "$profile"' EXIT
python3 "$root/tools/docs/md2html.py" "$root/docs/KULLANIM.md" "$html" "$root/tools/docs/kullanim.css"
# A stale PDF must never pass the checks below as if Chrome had written it.
rm -f "$pdf"
# Every host name resolves to nothing, so printing cannot fetch from the network.
"$chrome" --headless --disable-gpu --no-first-run --no-default-browser-check \
  --disable-background-networking --disable-sync --disable-extensions \
  --host-resolver-rules="MAP * ~NOTFOUND" \
  --user-data-dir="$profile" \
  --no-pdf-header-footer --print-to-pdf="$pdf" "file://$html"
if [ ! -s "$pdf" ]; then
  echo "Chrome did not write docs/KULLANIM.pdf" >&2
  exit 1
fi
size=$(stat -f %z "$pdf" 2>/dev/null || stat -c %s "$pdf")
if [ "$size" -gt 15728640 ]; then
  echo "KULLANIM.pdf is larger than 15 MB ($size bytes)" >&2
  exit 1
fi
echo "docs/KULLANIM.pdf $size bytes"
