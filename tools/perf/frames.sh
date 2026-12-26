#!/bin/bash
# Measures the janky frame share of the screen on display while it is scrolled.
#
# Usage: frames.sh <serial> <package> [swipes]
#   swipes  vertical swipes performed (default 20): up, then down, half each
#
# The frame statistics are reset (`dumpsys gfxinfo <package> reset`), the screen on display is
# scrolled with `input swipe` at three quarters of the display width (the text pane of the
# side-by-side reader, clear of the divider in the middle), then `dumpsys gfxinfo` is read.
# Open the screen to measure (the reader on a page with text) before running the script.
#
# Environment:
#   SWIPE_MS  duration of one swipe in ms (default 300)
#   LIMIT     janky share in percent that still passes (default 5)
#   OUT       CSV file; one row is appended, a header is written once
#   ADB       adb binary (default: adb on PATH, else the Android SDK's)
#
# Output: `frames=<n> janky=<n> janky_pct=<x> limit=<x> result=geçti|geçmedi`. Exit status 0
# when the share is within LIMIT, 1 when it is over or no frame was drawn, 2 on usage or device
# errors.
set -uo pipefail

if [ $# -lt 2 ]; then
  sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
SWIPES=${3:-20}
SWIPE_MS=${SWIPE_MS:-300}
LIMIT=${LIMIT:-5}
OUT=${OUT:-}
if [ -z "${ADB:-}" ]; then
  ADB=$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")
fi
adb_() { "$ADB" -s "$SERIAL" "$@"; }

size=$(adb_ shell wm size 2>/dev/null | tr -d '\r' | awk -F': ' '/Override size/ {o=$2} /Physical size/ {p=$2} END {print (o != "" ? o : p)}')
if [[ "$size" != *x* ]]; then
  echo "display size of $SERIAL not read" >&2
  exit 2
fi
width=${size%x*}
height=${size#*x}
x=$((width * 3 / 4))
top=$((height * 3 / 10))
bottom=$((height * 7 / 10))

adb_ shell dumpsys gfxinfo "$PKG" reset >/dev/null
for i in $(seq 1 "$SWIPES"); do
  if [ "$i" -le $((SWIPES / 2)) ]; then
    adb_ shell input swipe "$x" "$bottom" "$x" "$top" "$SWIPE_MS"
  else
    adb_ shell input swipe "$x" "$top" "$x" "$bottom" "$SWIPE_MS"
  fi
done
sleep 1
stats=$(adb_ shell dumpsys gfxinfo "$PKG" | tr -d '\r')
frames=$(echo "$stats" | sed -n 's/^Total frames rendered: \([0-9]*\).*/\1/p' | head -1)
janky=$(echo "$stats" | sed -n 's/^Janky frames: \([0-9]*\).*/\1/p' | head -1)

if [ -z "$frames" ] || [ "$frames" -eq 0 ]; then
  echo "frames=0 janky= janky_pct= limit=$LIMIT result=geçmedi (no frame drawn)"
  [ -n "$OUT" ] && { [ -s "$OUT" ] || echo "serial,package,swipes,frames,janky,janky_pct,limit_pct,result" >"$OUT"; echo "$SERIAL,$PKG,$SWIPES,0,,,$LIMIT,NO_FRAMES" >>"$OUT"; }
  exit 1
fi
pct=$(awk -v j="$janky" -v f="$frames" 'BEGIN {printf "%.2f", 100 * j / f}')
pass=$(awk -v p="$pct" -v l="$LIMIT" 'BEGIN {print (p <= l) ? "geçti" : "geçmedi"}')
echo "frames=$frames janky=$janky janky_pct=$pct limit=$LIMIT result=$pass"
if [ -n "$OUT" ]; then
  [ -s "$OUT" ] || echo "serial,package,swipes,frames,janky,janky_pct,limit_pct,result" >"$OUT"
  echo "$SERIAL,$PKG,$SWIPES,$frames,$janky,$pct,$LIMIT,$pass" >>"$OUT"
fi
[ "$pass" = geçti ]
