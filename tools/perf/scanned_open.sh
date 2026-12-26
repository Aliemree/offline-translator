#!/bin/bash
# Measures how fast a book opens from a cold start: first page picture, first OCR text and the
# book's language, each in ms after the launch.
#
# Usage: scanned_open.sh <serial> <package> <book-id> [runs]
#   book-id  id of a book already in the library (the reader opens it through the
#            dev.aliemree.okumahane.OPEN_BOOK extra of the launcher activity)
#   runs     measured cold opens (default 3)
#
# Before every run the app is stopped and the book's stored language, page texts and
# translations are deleted, so the language is detected and the pages are read again. Reading
# position, bookmarks and the book itself are kept. This needs a debuggable build (run-as) and
# sqlite3 on the device (emulator images have it).
#
# Times come from the app's debug log, relative to the launch line of ActivityTaskManager:
#   shown_ms     the activity's first frame (ActivityTaskManager "Displayed"); the book starts
#                opening here, so image_ms - shown_ms is the time from the open book to its page
#   image_ms     first reader page picture drawn for a visible page   (PdfRender)
#   ocr_ms       end of the first page OCR                            (PageTextSource)
#   language_ms  the book's language known (or found unknown)         (BookTextServices)
# A value that did not appear within TIMEOUT seconds stays empty.
#
# Environment:
#   TIMEOUT  seconds to wait for the language line (default 30)
#   PAGE     reading position set before each run (page index); unset keeps the stored one
#   OUT      CSV file; rows are appended, a header is written once
#   ADB      adb binary (default: adb on PATH, else the Android SDK's)
#
# Exit status 0 when every run reported a language line, 1 otherwise, 2 on usage or device errors.
set -uo pipefail

if [ $# -lt 3 ]; then
  sed -n '2,29p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
BOOK=$3
RUNS=${4:-3}
TIMEOUT=${TIMEOUT:-30}
OUT=${OUT:-}
if [ -z "${ADB:-}" ]; then
  ADB=$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")
fi
adb_() { "$ADB" -s "$SERIAL" "$@"; }

if [[ ! "$BOOK" =~ ^[A-Za-z0-9-]+$ ]]; then
  echo "book id must be letters, digits and dashes" >&2
  exit 2
fi
if [ -n "${PAGE:-}" ] && [[ ! "$PAGE" =~ ^[0-9]+$ ]]; then
  echo "PAGE must be a page index (digits only)" >&2
  exit 2
fi
ACTIVITY=$(adb_ shell cmd package resolve-activity --brief "$PKG" 2>/dev/null | tail -1 | tr -d '\r')
if [[ "$ACTIVITY" != */* ]]; then
  echo "no launcher activity for $PKG on $SERIAL" >&2
  exit 2
fi
if [ -n "$OUT" ] && [ ! -s "$OUT" ]; then
  echo "serial,package,run,shown_ms,image_ms,ocr_ms,language_ms,language_known" >"$OUT"
fi

# Only the language is reset, so detection runs again; the book's voice, speed, read mode,
# Ottoman layer and view mode stay.
sql="UPDATE book_settings SET sourceLanguage=NULL, translate=0 WHERE bookId='$BOOK'; DELETE FROM page_texts WHERE bookId='$BOOK'; DELETE FROM segment_translations WHERE bookId='$BOOK';"
if [ -n "${PAGE:-}" ]; then
  sql="$sql UPDATE reading_positions SET pageIndex=$PAGE, pageOffsetFraction=0 WHERE bookId='$BOOK';"
fi

# Milliseconds between two "seconds.millis" epoch stamps.
ms_between() { awk -v a="$1" -v b="$2" 'BEGIN {printf "%d", (b - a) * 1000}'; }

failed=0
for run in $(seq 1 "$RUNS"); do
  adb_ shell am force-stop "$PKG"
  if ! adb_ shell "run-as $PKG sqlite3 databases/okumahane.db \"$sql\"" >/dev/null; then
    echo "book data not reset (run-as or sqlite3 missing)" >&2
    exit 2
  fi
  adb_ logcat -c
  adb_ shell am start -W -n "$ACTIVITY" --es dev.aliemree.okumahane.OPEN_BOOK "$BOOK" >/dev/null
  log=""
  for _ in $(seq 1 "$TIMEOUT"); do
    log=$(adb_ logcat -d -v epoch 2>/dev/null | tr -d '\r')
    echo "$log" | grep -q "BookTextServices: Book language ready" && break
    sleep 1
  done
  t0=$(echo "$log" | grep -m1 "ActivityTaskManager: START u0.*$PKG" | awk '{print $1}')
  tshown=$(echo "$log" | grep -m1 "ActivityTaskManager: Displayed $PKG/" | awk '{print $1}')
  timg=$(echo "$log" | grep -m1 "PdfRender: page [0-9]* [A-Z_]* visible=true" | awk '{print $1}')
  tocr=$(echo "$log" | grep -m1 "PageTextSource: Page [0-9]*: OCR in" | awk '{print $1}')
  langline=$(echo "$log" | grep -m1 "BookTextServices: Book language ready")
  tlang=$(echo "$langline" | awk '{print $1}')
  known=$(echo "$langline" | sed -n 's/.*known=\([a-z]*\).*/\1/p')
  shown_ms=""; image_ms=""; ocr_ms=""; language_ms=""
  if [ -n "$t0" ]; then
    [ -n "$tshown" ] && shown_ms=$(ms_between "$t0" "$tshown")
    [ -n "$timg" ] && image_ms=$(ms_between "$t0" "$timg")
    [ -n "$tocr" ] && ocr_ms=$(ms_between "$t0" "$tocr")
    [ -n "$tlang" ] && language_ms=$(ms_between "$t0" "$tlang")
  fi
  [ -z "$language_ms" ] && failed=1
  echo "run=$run shown_ms=$shown_ms image_ms=$image_ms ocr_ms=$ocr_ms language_ms=$language_ms language_known=$known"
  [ -n "$OUT" ] && echo "$SERIAL,$PKG,$run,$shown_ms,$image_ms,$ocr_ms,$language_ms,$known" >>"$OUT"
done
exit $failed
