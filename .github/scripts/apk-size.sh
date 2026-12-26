#!/usr/bin/env bash
# APK size gate: compares a release arm64 APK with docs/apk-size-baseline.txt.
#
# Usage: apk-size.sh <release arm64 APK> [baseline file]
#
# Measures the uncompressed size of lib/arm64-v8a/libbindings.so (from the APK's zip index) and
# the APK's estimated download size (`apkanalyzer apk download-size`). Exits 1 when either grew by
# more than LIMIT_BYTES (400 KB) over the baseline, 2 on a usage or tool error. Each baseline
# includes the growth the baseline file accepts (libbindings_so_accepted_growth_bytes,
# apk_download_accepted_growth_bytes).
# Sizes only; no file content is read or printed.
set -euo pipefail

LIMIT_BYTES=409600
apk="${1:-}"
baseline="${2:-$(dirname "$0")/../../docs/apk-size-baseline.txt}"
if [ -z "$apk" ] || [ ! -f "$apk" ]; then
  echo "usage: $0 <release arm64 APK> [baseline file]" >&2
  exit 2
fi
if [ ! -f "$baseline" ]; then
  echo "baseline not found: $baseline" >&2
  exit 2
fi

analyzer=$(command -v apkanalyzer || true)
if [ -z "$analyzer" ] && [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" ]; then
  analyzer="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
fi
if [ -z "$analyzer" ]; then
  echo "apkanalyzer not found (PATH or \$ANDROID_HOME/cmdline-tools/latest/bin)" >&2
  exit 2
fi

lib_path="lib/arm64-v8a/libbindings.so"
if ! "$analyzer" files list "$apk" | grep -qx "/$lib_path"; then
  echo "$lib_path is missing from the APK" >&2
  exit 1
fi
lib_bytes=$(unzip -l "$apk" "$lib_path" | awk -v p="$lib_path" '$4 == p { print $1 }')
download_bytes=$("$analyzer" apk download-size "$apk")

value() { sed -n "s/^$1=//p" "$baseline"; }
base_lib=$(value libbindings_so_bytes)
base_download=$(value apk_download_bytes)
if [ -z "$base_lib" ] || [ -z "$base_download" ]; then
  echo "baseline lacks libbindings_so_bytes or apk_download_bytes" >&2
  exit 2
fi
# Growth recorded in the baseline file as a deliberate decision counts as part of the baseline.
accepted_lib=$(value libbindings_so_accepted_growth_bytes)
base_lib=$((base_lib + ${accepted_lib:-0}))
accepted_download=$(value apk_download_accepted_growth_bytes)
base_download=$((base_download + ${accepted_download:-0}))

lib_delta=$((lib_bytes - base_lib))
download_delta=$((download_bytes - base_download))
echo "libbindings.so: $lib_bytes bytes (baseline $base_lib, change $lib_delta)"
echo "download size:  $download_bytes bytes (baseline $base_download, change $download_delta)"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "| APK size (arm64 release) | bytes | baseline | change |"
    echo "|---|---|---|---|"
    echo "| libbindings.so | $lib_bytes | $base_lib | $lib_delta |"
    echo "| download size | $download_bytes | $base_download | $download_delta |"
  } >> "$GITHUB_STEP_SUMMARY"
fi

status=0
if [ "$lib_delta" -gt "$LIMIT_BYTES" ]; then
  echo "libbindings.so grew by more than $LIMIT_BYTES bytes" >&2
  status=1
fi
if [ "$download_delta" -gt "$LIMIT_BYTES" ]; then
  echo "download size grew by more than $LIMIT_BYTES bytes" >&2
  status=1
fi
exit $status
