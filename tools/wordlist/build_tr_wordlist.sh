#!/usr/bin/env bash
# Builds the Turkish word list pack (tr_words_v1.fst) from the hunspell-tr
# dictionary of the Turkish Data Depository (https://github.com/tdd-ai/hunspell-tr).
#
# Usage: build_tr_wordlist.sh <hunspell-tr dir> <out.fst>
#
# The dictionary is used at commit PIN_SHA, the last commit whose LICENSE is
# the MIT license; the later commit only replaces LICENSE (MPL-2.0) and does
# not change tr_TR.aff or tr_TR.dic. A missing <hunspell-tr dir> is cloned;
# an existing one must hold PIN_SHA. Only the data files tr_TR.aff and
# tr_TR.dic are read; nothing from the clone is executed.
#
# Expansion: every suffix class of this tr_TR.aff is a single rule that
# strips nothing, has no condition and no continuation class
# ("SFX <n> 0 <suffix> ."), so a dictionary entry "stem/a,b" expands to the
# stem and stem+suffix(a), stem+suffix(b). The script checks that shape and
# stops on any other rule, instead of needing hunspell's unmunch.
#
# All forms are kept. Folding, sorting and de-duplication happen in the
# wordlist_fst example (the app's own fold rule), which also refuses an
# output without the expected words. Set WORDLIST_FST to a built
# wordlist_fst binary to skip the cargo build.
set -euo pipefail

PIN_SHA=90d96b055662e7919b22f67f85fe232d7f2f73e1
REPO_URL=https://github.com/tdd-ai/hunspell-tr.git
EXPECT="evlerimizden,gittik,kitaplar,çarşıya,annemle,istanbul"
MIN_FORMS=200000
MAX_BYTES=$((24 * 1024 * 1024))

if [ $# -ne 2 ]; then
  echo "usage: $0 <hunspell-tr dir> <out.fst>" >&2
  exit 2
fi
SRC=$1
OUT=$2
HERE=$(cd "$(dirname "$0")" && pwd)
BINDINGS=$HERE/../../app/src/main/bindings

# Network fetches retry with a growing pause: a dropped connection or a
# failed TLS handshake is often transient.
retry() {
  local n=1
  until "$@"; do
    if [ $n -ge 4 ]; then
      echo "failed after $n attempts: $*" >&2
      return 1
    fi
    sleep $((n * 10))
    n=$((n + 1))
  done
}

if [ ! -d "$SRC/.git" ]; then
  rm -rf "$SRC"
  retry git clone --quiet "$REPO_URL" "$SRC"
fi
if ! git -C "$SRC" cat-file -e "$PIN_SHA^{commit}" 2>/dev/null; then
  retry git -C "$SRC" fetch --quiet origin
fi
git -C "$SRC" -c advice.detachedHead=false checkout --quiet "$PIN_SHA"
[ "$(git -C "$SRC" rev-parse HEAD)" = "$PIN_SHA" ] || { echo "hunspell-tr is not at $PIN_SHA" >&2; exit 1; }
git -C "$SRC" diff --quiet HEAD -- tr_TR.aff tr_TR.dic LICENSE || { echo "hunspell-tr data files are modified" >&2; exit 1; }
head -n 1 "$SRC/LICENSE" | grep -qx 'MIT License' || { echo "LICENSE at $PIN_SHA is not MIT" >&2; exit 1; }

# Every line of tr_TR.aff must be a known header, blank, an SFX class header
# "SFX n N 1" or a plain rule "SFX n 0 suffix .".
LC_ALL=C awk '
  /^(LANG|SET|TRY|FLAG) / || /^[[:space:]]*$/ { next }
  $1 == "SFX" && NF == 4 && $3 == "N" && $4 == "1" { next }
  $1 == "SFX" && NF == 5 && $3 == "0" && $5 == "." && $4 !~ /\// { next }
  { printf "unsupported tr_TR.aff line %d: %s\n", NR, $0 > "/dev/stderr"; bad = 1; exit }
  END { exit bad }
' "$SRC/tr_TR.aff"
grep -qx 'FLAG num' "$SRC/tr_TR.aff" || { echo "tr_TR.aff does not use numeric flags" >&2; exit 1; }
grep -qx 'SET UTF-8' "$SRC/tr_TR.aff" || { echo "tr_TR.aff is not UTF-8" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
LC_ALL=C awk '
  FNR == NR { if ($1 == "SFX" && NF == 5) suffix[$2] = $4; next }
  FNR == 1 { next }
  {
    entry = $0
    sub(/[[:space:]]+$/, "", entry)
    if (entry == "") next
    slash = index(entry, "/")
    if (slash == 0) { print entry; next }
    stem = substr(entry, 1, slash - 1)
    print stem
    n = split(substr(entry, slash + 1), flags, ",")
    for (i = 1; i <= n; i++) {
      if (!(flags[i] in suffix)) { printf "unknown flag %s on line %d\n", flags[i], FNR > "/dev/stderr"; exit 1 }
      print stem suffix[flags[i]]
    }
  }
' "$SRC/tr_TR.aff" "$SRC/tr_TR.dic" > "$WORK/forms.txt"
echo "expanded forms: $(wc -l < "$WORK/forms.txt")"

if [ -n "${WORDLIST_FST:-}" ]; then
  "$WORDLIST_FST" "$WORK/forms.txt" "$OUT" --expect "$EXPECT" --min "$MIN_FORMS"
else
  (cd "$BINDINGS" && cargo run --quiet --release --no-default-features --features scan-eval \
    --example wordlist_fst -- "$WORK/forms.txt" "$OUT" --expect "$EXPECT" --min "$MIN_FORMS")
fi

BYTES=$(wc -c < "$OUT" | tr -d ' ')
if [ "$BYTES" -gt "$MAX_BYTES" ]; then
  echo "$OUT is $BYTES bytes, above the $MAX_BYTES byte limit" >&2
  rm -f "$OUT"
  exit 1
fi
SHA=$(shasum -a 256 "$OUT" | cut -d' ' -f1)
echo "source: $REPO_URL @ $PIN_SHA (MIT)"
echo "out: $OUT"
echo "size: $BYTES"
echo "sha256: $SHA"
