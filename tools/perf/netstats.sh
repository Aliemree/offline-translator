#!/bin/bash
# Counts the network bytes the app's UID sends and receives while it sits idle.
#
# Usage: netstats.sh <serial> <package> [minutes]
#   minutes  idle time measured (default 30)
#
# The counters come from the kernel's per-UID traffic map (`dumpsys netstats`, mAppUidStatsMap),
# read at the start and at the end; the difference is the traffic of the whole window, from
# every process of the UID. Start no download during the window: the target is 0 bytes.
#
# Environment:
#   OUT   CSV file; one row is appended, a header is written once
#   ADB   adb binary (default: adb on PATH, else the Android SDK's)
#
# Output: `uid=<n> minutes=<n> rx_bytes=<n> tx_bytes=<n> uid_row=yes|no result=geçti|geçmedi`
# (uid_row=no: the UID never used the network, so both counts are 0). Exit status 0 when both
# counts are 0, 1 when any byte moved, 2 on usage or device errors (no UID, no counter map, or a
# counter map whose column header is not the expected one).
set -uo pipefail

if [ $# -lt 2 ]; then
  sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
MINUTES=${3:-30}
OUT=${OUT:-}
if [ -z "${ADB:-}" ]; then
  ADB=$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")
fi
adb_() { "$ADB" -s "$SERIAL" "$@"; }

uid=$(adb_ shell dumpsys package "$PKG" 2>/dev/null | tr -d '\r' | sed -n 's/.*appId=\([0-9]*\).*/\1/p; s/.*userId=\([0-9]*\).*/\1/p' | head -1)
if [ -z "$uid" ]; then
  echo "no UID for $PKG on $SERIAL" >&2
  exit 2
fi

# Prints "<rx> <tx> <row>" for the UID, row 1 when the UID has a row. A UID that has not used the
# network yet has no row and reads 0 0, but only under the expected column header
# (uid rxBytes rxPackets txBytes txPackets); any other layout fails, so a changed format is never
# read as an idle app.
counters() {
  adb_ shell dumpsys netstats 2>/dev/null | tr -d '\r' | awk -v uid="$uid" '
    /mAppUidStatsMap:/ {inmap = 1; header = 0; next}
    inmap && !header {
      if ($1 == "uid" && $2 == "rxBytes" && $3 == "rxPackets" && $4 == "txBytes" && $5 == "txPackets") {header = 1; ok = 1; next}
      inmap = 0
    }
    inmap && /^ *m[A-Z]/ {inmap = 0}
    inmap && $1 == uid {rx = $2; tx = $4; row = 1}
    END {if (!ok) exit 1; print (rx == "" ? 0 : rx), (tx == "" ? 0 : tx), (row ? 1 : 0)}'
}

before=$(counters) || {
  echo "no per-UID counter map with the expected columns in dumpsys netstats on $SERIAL" >&2
  exit 2
}
sleep $((MINUTES * 60))
after=$(counters) || {
  echo "no per-UID counter map with the expected columns in dumpsys netstats on $SERIAL" >&2
  exit 2
}
read -r rx0 tx0 row0 <<<"$before"
read -r rx1 tx1 row1 <<<"$after"
rx=$((rx1 - rx0))
tx=$((tx1 - tx0))
pass=$([ "$rx" -eq 0 ] && [ "$tx" -eq 0 ] && echo geçti || echo geçmedi)
uid_row=$([ "$row0$row1" = 00 ] && echo no || echo yes)
echo "uid=$uid minutes=$MINUTES rx_bytes=$rx tx_bytes=$tx uid_row=$uid_row result=$pass"
if [ -n "$OUT" ]; then
  [ -s "$OUT" ] || echo "serial,package,uid,minutes,rx_bytes,tx_bytes,uid_row,result" >"$OUT"
  echo "$SERIAL,$PKG,$uid,$MINUTES,$rx,$tx,$uid_row,$pass" >>"$OUT"
fi
[ "$pass" = geçti ]
