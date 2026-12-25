#!/bin/bash
# Measures the app's memory in the 4 GB budget scenarios and writes one CSV row per scenario.
#
# Usage: mem_scenarios.sh <serial> <package> [scenario...]
#   scenario: S1 S2 S3 S4 S5 (default: all)
#     S1  reading + translation pane + narration
#     S2  camera with narration paused
#     S3  scanner session of 50 pages + export
#     S4  Ottoman book + translation pane
#     S5  OCR release: TRIM_MEMORY_RUNNING_CRITICAL in front, then TRIM_MEMORY_BACKGROUND
#         after HOME. Start it with OCR loaded (a scanned page open in the reader). It passes
#         only when the PSS drop reaches 80% of the OCR model size on disk AND the
#         EngineMemoryGovernor log shows OCR among the released engines.
#
# S1-S4 sample `dumpsys meminfo <package>` once a second for DURATION seconds and keep the
# highest TOTAL PSS. The scenario is driven either by DRIVER_DIR/<scenario>.sh (run in the
# background with <serial> <package> as arguments; sampling stops when it exits, or after
# DURATION) or by a person on the device while the script counts down.
#
# Environment:
#   DURATION      seconds per S1-S4 scenario without a driver (default 90)
#   DRIVER_DIR    directory holding S1.sh..S5.sh drivers (optional)
#   OUT           CSV file (default ./mem.csv); rows are appended, a header is written once
#   BUDGET_MB     TOTAL PSS limit for S1-S4 (default 900)
#   OCR_MODEL_MB  OCR model size in MB for S5. Without it the script reads the size of ocr/ and
#                 ppocr/ under the app files directory (needs a debuggable build for run-as) or
#                 under the external base directory (Documents/<package>, Android/data/<package>/files).
#                 A release build with internal storage therefore needs OCR_MODEL_MB; when no size
#                 can be read, S5 is written as NO_MODEL_SIZE and fails.
#   ADB           adb binary (default: adb on PATH, else the Android SDK's)
#
# S5 needs a freshly started process: the system refuses a trim level lower than the last one
# it sent, and such a run is written as NOT_SENT.
#
# CSV columns: samples is the number of meminfo samples taken; peak_total_pss_mb,
# peak_native_pss_mb and budget_mb are S1-S4 values and stay empty for S5, whose before/after
# values are in the note.
#
# Exit status: 0 when every measured scenario is within budget, 1 when one is over, 2 on usage
# or device errors.
set -uo pipefail

if [ $# -lt 2 ]; then
  sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
shift 2
SCENARIOS=("$@")
[ ${#SCENARIOS[@]} -eq 0 ] && SCENARIOS=(S1 S2 S3 S4 S5)

DURATION=${DURATION:-90}
OUT=${OUT:-./mem.csv}
BUDGET_MB=${BUDGET_MB:-900}
if [ -z "${ADB:-}" ]; then
  ADB=$(command -v adb || echo "${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb")
fi
A=("$ADB" -s "$SERIAL")

"${A[@]}" get-state >/dev/null 2>&1 || { echo "device $SERIAL not reachable" >&2; exit 2; }
[ -f "$OUT" ] || echo "time,serial,scenario,samples,peak_total_pss_mb,peak_native_pss_mb,budget_mb,verdict,note" >"$OUT"

# Prints "<total_pss_kb> <native_pss_kb>" or nothing when the process is not running.
sample() {
  "${A[@]}" shell dumpsys meminfo "$PKG" 2>/dev/null | awk '
    /^ *Native Heap:/ { native = $3 }
    /^ *TOTAL PSS:/   { total = $3 }
    END { if (total != "") print total, (native == "" ? 0 : native) }'
}

mb() { awk -v kb="$1" 'BEGIN { printf "%.1f", kb / 1024 }'; }

row() { echo "$(date '+%Y-%m-%dT%H:%M:%S'),$SERIAL,$1,$2,$3,$4,$5,$6,$7" >>"$OUT"; }

# Sum of the size lines `du -sk` prints for a device command; error lines are ignored.
du_kb() { "${A[@]}" shell "$1" 2>/dev/null | awk '$1 ~ /^[0-9]+$/ { s += $1 } END { print s + 0 }'; }

# Prints the OCR model size in MB, or nothing when it cannot be read. Zero is never printed:
# an unread size would make every drop pass.
ocr_model_mb() {
  if [ -n "${OCR_MODEL_MB:-}" ]; then echo "$OCR_MODEL_MB"; return; fi
  local kb dir
  kb=$(du_kb "run-as $PKG du -sk files/ocr files/ppocr")
  for dir in "/sdcard/Documents/$PKG" "/sdcard/Android/data/$PKG/files"; do
    ((kb > 0)) && break
    kb=$(du_kb "du -sk $dir/ocr $dir/ppocr")
  done
  ((kb > 0)) && mb "$kb"
}

over=0

peak_scenario() {
  local name=$1 driver="" driver_pid="" peak=0 peak_native=0 samples=0 missing=0 s total native
  [ -n "${DRIVER_DIR:-}" ] && [ -x "$DRIVER_DIR/$name.sh" ] && driver="$DRIVER_DIR/$name.sh"
  if [ -n "$driver" ]; then
    "$driver" "$SERIAL" "$PKG" &
    driver_pid=$!
  else
    echo "$name: drive the scenario on the device now; sampling for $DURATION s"
  fi
  for ((s = 0; s < DURATION; s++)); do
    read -r total native <<<"$(sample)"
    if [ -n "${total:-}" ]; then
      samples=$((samples + 1))
      ((total > peak)) && peak=$total
      ((native > peak_native)) && peak_native=$native
    else
      missing=$((missing + 1))
    fi
    if [ -n "$driver_pid" ] && ! kill -0 "$driver_pid" 2>/dev/null; then break; fi
    sleep 1
  done
  local driver_status=0
  if [ -n "$driver_pid" ]; then
    kill "$driver_pid" 2>/dev/null
    wait "$driver_pid" 2>/dev/null
    driver_status=$?
  fi
  local verdict note="missing samples $missing"
  # A status of 128 or more is the kill above, sent when DURATION ran out.
  local driver_failed=0
  if [ "$driver_status" -ne 0 ] && [ "$driver_status" -lt 128 ]; then
    driver_failed=1
    note="$note; driver exit $driver_status"
  fi
  if ((driver_failed)); then
    # A driver that stopped early did not run the scenario, so its peak is not a measurement.
    verdict=DRIVER_FAILED
    over=1
  elif ((samples == 0)); then
    verdict=NO_DATA
    over=1
  elif ((peak > BUDGET_MB * 1024)); then
    verdict=OVER
    over=1
  else
    verdict=OK
  fi
  row "$name" "$samples" "$(mb $peak)" "$(mb $peak_native)" "$BUDGET_MB" "$verdict" "$note"
  echo "$name: peak TOTAL PSS $(mb $peak) MB (native $(mb $peak_native) MB), $samples samples, $verdict"
}

# Prints "<average_kb> <samples>" over three samples one second apart, so a single garbage
# collection does not decide; the average is empty when the process was not running.
settled() {
  local t=0 n=0 i total native
  for i in 1 2 3; do
    read -r total native <<<"$(sample)"
    if [ -n "${total:-}" ]; then t=$((t + total)); n=$((n + 1)); fi
    sleep 1
  done
  if ((n > 0)); then echo "$((t / n)) $n"; else echo " 0"; fi
}

trim_scenario() {
  # A driver that fails has not loaded OCR, so its run cannot show the release.
  local prep=0
  if [ -n "${DRIVER_DIR:-}" ] && [ -x "$DRIVER_DIR/S5.sh" ]; then
    "$DRIVER_DIR/S5.sh" "$SERIAL" "$PKG" || prep=$?
  fi
  local model before critical background n taken=0
  model=$(ocr_model_mb)
  read -r before n <<<"$(settled)"
  taken=$((taken + n))
  if [ -z "$before" ]; then
    row S5 "$taken" "" "" "" NO_DATA "process not running"
    echo "S5: process not running"
    over=1
    return
  fi
  local refused=""
  # The system keeps the last trim level of a process and refuses a lower one until the process
  # restarts, so a refusal makes the run void rather than a measurement.
  trim() { "${A[@]}" shell am send-trim-memory "$PKG" "$1" 2>&1 | grep -q Exception && refused="$refused $1"; }
  # The governor log since this moment is the proof that OCR itself was released: the PSS drop
  # also contains the translation and speech engines that RUNNING_CRITICAL frees.
  local since
  since=$("${A[@]}" shell date "'+%m-%d %H:%M:%S.000'" | tr -d '\r')
  trim RUNNING_CRITICAL
  sleep 5
  read -r critical n <<<"$(settled)"
  taken=$((taken + n))
  local released
  released=$("${A[@]}" shell logcat -d -T "'$since'" -s EngineMemoryGovernor:I 2>/dev/null | grep -c 'Released \[[^]]*OCR')
  # A background trim level is refused for a process in front, so the app goes behind HOME.
  "${A[@]}" shell input keyevent KEYCODE_HOME
  sleep 3
  trim BACKGROUND
  sleep 5
  read -r background n <<<"$(settled)"
  taken=$((taken + n))
  local low=${critical:-$before}
  [ -n "$background" ] && ((background < low)) && low=$background
  local drop_kb=$((before - low))
  local need=0
  [ -n "$model" ] && need=$(awk -v m="$model" 'BEGIN { printf "%d", m * 1024 * 0.8 }')
  local verdict=OK
  if ((prep != 0)); then
    verdict=DRIVER_FAILED
    over=1
  elif [ -n "$refused" ]; then
    verdict=NOT_SENT
    over=1
  elif ((need <= 0)); then
    verdict=NO_MODEL_SIZE
    over=1
  elif ((released == 0)); then
    verdict=NO_OCR_RELEASE
    over=1
  elif ((drop_kb < need)); then
    verdict=SHORT
    over=1
  fi
  local note="refused:${refused:- none}; before $(mb $before) MB; after RUNNING_CRITICAL $(mb ${critical:-0}) MB; after BACKGROUND $(mb ${background:-0}) MB; drop $(mb $drop_kb) MB; OCR models ${model:-unknown} MB; need $(mb $need) MB; governor OCR release lines $released"
  row S5 "$taken" "" "" "" "$verdict" "$note"
  echo "S5: $note; $verdict"
}

for name in "${SCENARIOS[@]}"; do
  case $name in
    S1 | S2 | S3 | S4) peak_scenario "$name" ;;
    S5) trim_scenario ;;
    *) echo "unknown scenario $name" >&2; exit 2 ;;
  esac
done
echo "results appended to $OUT"
exit $over
