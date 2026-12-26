#!/bin/bash
# Measures app start-up with `am start -W` and prints the median TotalTime of REPS launches.
#
# Usage: start.sh <serial> <package> soğuk|ılık [activity]
#   soğuk (cold)  the process is stopped (`am force-stop`) before every launch
#   ılık  (warm)  the app is started once, then before every launch its task is closed with
#                 BACK while the process stays alive, so the activity is created again
#   activity      component to start (default: the launcher activity of <package>)
#
# Environment:
#   REPS    launches measured (default 5)
#   PAUSE   seconds the app is left on screen after each launch (default 3), so start-up work
#           of one launch does not overlap the next
#   OUT     CSV file; one row per launch and one median row are appended, a header is written once
#   ADB     adb binary (default: adb on PATH, else the Android SDK's)
#
# Every row carries the LaunchState Android reports (COLD, WARM, HOT). A launch whose state does
# not match the requested mode is printed with a warning and left out of the median, so a warm
# run never counts a cold launch or the other way round.
#
# Output: one line per launch, then `median_ms=<n> runs=<n>`. Exit status 0 when at least one
# launch matched the mode, 1 when none did, 2 on usage or device errors.
set -uo pipefail

if [ $# -lt 3 ]; then
  sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
MODE=$3
REPS=${REPS:-5}
PAUSE=${PAUSE:-3}
OUT=${OUT:-}
if [ -z "${ADB:-}" ]; then
  ADB=$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")
fi
adb_() { "$ADB" -s "$SERIAL" "$@"; }

case "$MODE" in
  soğuk | cold) EXPECT=COLD ;;
  ılık | warm) EXPECT=WARM ;;
  *)
    echo "mode must be soğuk or ılık" >&2
    exit 2
    ;;
esac

ACTIVITY=${4:-$(adb_ shell cmd package resolve-activity --brief "$PKG" 2>/dev/null | tail -1 | tr -d '\r')}
if [[ "$ACTIVITY" != */* ]]; then
  echo "no launcher activity for $PKG on $SERIAL" >&2
  exit 2
fi

if [ -n "$OUT" ] && [ ! -s "$OUT" ]; then
  echo "serial,package,mode,run,launch_state,total_time_ms,note" >"$OUT"
fi

launch() {
  adb_ shell am start -W -n "$ACTIVITY" 2>&1 | tr -d '\r'
}

if [ "$EXPECT" = WARM ]; then
  adb_ shell am force-stop "$PKG"
  launch >/dev/null
  sleep "$PAUSE"
fi

times=()
for run in $(seq 1 "$REPS"); do
  if [ "$EXPECT" = COLD ]; then
    adb_ shell am force-stop "$PKG"
    sleep 1
  else
    adb_ shell input keyevent KEYCODE_BACK
    sleep 1
  fi
  result=$(launch)
  state=$(echo "$result" | sed -n 's/^LaunchState: //p')
  total=$(echo "$result" | sed -n 's/^TotalTime: //p')
  note=""
  if [ -z "$total" ]; then
    note="no TotalTime"
  elif [ "$state" != "$EXPECT" ]; then
    note="state $state, not $EXPECT"
  else
    times+=("$total")
  fi
  echo "run=$run state=${state:-?} total_ms=${total:-} ${note:+WARNING: $note}"
  [ -n "$OUT" ] && echo "$SERIAL,$PKG,$EXPECT,$run,${state:-},${total:-},$note" >>"$OUT"
  sleep "$PAUSE"
done

if [ ${#times[@]} -eq 0 ]; then
  echo "median_ms= runs=0"
  exit 1
fi
median=$(printf '%s\n' "${times[@]}" | sort -n | awk '{a[NR]=$1} END {if (NR % 2) print a[(NR+1)/2]; else print int((a[NR/2]+a[NR/2+1])/2)}')
echo "median_ms=$median runs=${#times[@]}"
[ -n "$OUT" ] && echo "$SERIAL,$PKG,$EXPECT,median,,$median,${#times[@]} runs" >>"$OUT"
exit 0
