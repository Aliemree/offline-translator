#!/usr/bin/env bash
# Usage: fetch-test-assets.sh <list> <root>
#
# Downloads every file in <list> (rows "<sha256> <size> <url> <target>"; a line whose first
# non-blank character is '#' is a comment, and a '#' anywhere else makes the row malformed)
# to <root>/<target> and checks its size and SHA-256. A .gz URL is decompressed first; the size
# and digest describe the installed file. A target that already matches (restored from the
# cache) is not downloaded again. Exits 1 on any malformed row, download error, size or digest
# mismatch, so CI never builds the androidTest APK with an unverified model.
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "usage: $0 <list> <root>" >&2
  exit 2
fi
list="$1"
root="$2"

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

size_of() {
  wc -c < "$1" | tr -d ' '
}

matches() {
  local file="$1" size="$2" sha="$3"
  [ -f "$file" ] && [ "$(size_of "$file")" = "$size" ] && [ "$(sha256_of "$file")" = "$sha" ]
}

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

lineno=0
failed=0
while IFS= read -r raw || [ -n "$raw" ]; do
  lineno=$((lineno + 1))
  read -r sha size url target extra <<< "$raw" || true
  [ -z "${sha:-}" ] && continue
  [[ "$sha" == \#* ]] && continue
  if [ -z "${target:-}" ] || [ -n "${extra:-}" ] || [[ "$raw" == *#* ]] \
     || ! [[ "$sha" =~ ^[0-9a-f]{64}$ ]] || ! [[ "$size" =~ ^[1-9][0-9]*$ ]] \
     || [[ "$url" != https://* ]] || [[ "$target" == /* ]] || [[ "/$target/" == */../* ]]; then
    echo "line $lineno: malformed row" >&2
    exit 1
  fi

  dest="$root/$target"
  if matches "$dest" "$size" "$sha"; then
    echo "ok (cached) $target"
    continue
  fi

  download="$tmp/download"
  # Bounded in time and size: a stalled host or an oversized body fails this row instead of
  # consuming the job's time budget or disk. A compressed body is never larger than the
  # installed file plus 1 MiB of container overhead.
  if ! curl -fsSL --retry 3 --proto '=https' --connect-timeout 30 --max-time 600 \
       --max-filesize $((size + 1048576)) -o "$download" "$url"; then
    echo "line $lineno: download failed: $url" >&2
    failed=1
    continue
  fi
  if [[ "$url" == *.gz ]]; then
    if ! gzip -t "$download" 2>/dev/null; then
      echo "line $lineno: not a gzip stream: $url" >&2
      failed=1
      continue
    fi
    # Writes at most one byte past the expected size, so a decompression bomb cannot fill the
    # disk; the size check below rejects the truncated file.
    gzip -dc "$download" | head -c $((size + 1)) > "$tmp/file" || true
  else
    mv "$download" "$tmp/file"
  fi

  actual_size=$(size_of "$tmp/file")
  actual_sha=$(sha256_of "$tmp/file")
  if [ "$actual_size" != "$size" ] || [ "$actual_sha" != "$sha" ]; then
    echo "line $lineno: mismatch for $target: size $actual_size (want $size), sha256 $actual_sha (want $sha)" >&2
    failed=1
    continue
  fi
  mkdir -p "$(dirname "$dest")"
  mv "$tmp/file" "$dest"
  echo "ok $target"
done < "$list"

exit "$failed"
