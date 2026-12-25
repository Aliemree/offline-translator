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
#         only when the same process (one PID) stays alive through every measurement, the
#         EngineMemoryGovernor log shows OCR released "on trim level 15" (not by its idle timer)
#         with no failed OCR release, AND the PSS drop reaches 80% of the OCR model size on
#         disk. The size is that of every installed OCR model, not of the models loaded for the
#         open page, and the drop also holds the translation and speech engines, so the 80% rule
#         is only a coarse floor; the log line is the proof that OCR was released.
#
# S1-S4 sample `dumpsys meminfo <package>` once a second for DURATION seconds and keep the
# highest TOTAL PSS. The scenario is driven either by DRIVER_DIR/<scenario>.sh (run in the
# background with <serial> <package> as arguments; sampling stops when it exits, or after
# DURATION) or by a person on the device while the script counts down.
#
# Environment:
#   DURATION      seconds per S1-S4 scenario (default 90); a driver still running then is stopped
#   MIN_SAMPLES   fewest meminfo samples an S1-S4 run needs to count (default 3)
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
# A driver passes when it exits 0, or when the script stopped it after DURATION. Any other exit,
# a signal included, is DRIVER_FAILED. An S1-S4 driver runs in its own process group, and the
# whole group is stopped when sampling ends, so no command it started drives the next scenario.
#
# CSV columns: samples is the number of meminfo samples taken; peak_total_pss_mb,
# peak_native_pss_mb and budget_mb are S1-S4 values and stay empty for S5, whose before/after
# values are in the note.
#
# Exit status: 0 when every measured scenario is within budget, 1 when one is over, 2 on usage
# or device errors.
set -uo pipefail

if [ $# -lt 2 ]; then
  sed -n '2,50p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
fi
SERIAL=$1
PKG=$2
shift 2
SCENARIOS=("$@")
[ ${#SCENARIOS[@]} -eq 0 ] && SCENARIOS=(S1 S2 S3 S4 S5)

DURATION=${DURATION:-90}
MIN_SAMPLES=${MIN_SAMPLES:-3}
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

# "<n> MB" for a measured value, "none" when the process was not running.
mb_or_none() { if [ -n "$1" ]; then echo "$(mb "$1") MB"; else echo none; fi; }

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
    # Job control gives the background driver its own process group, whose id is its PID.
    set -m
    "$driver" "$SERIAL" "$PKG" &
    driver_pid=$!
    set +m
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
  local driver_status=0 stopped=0
  if [ -n "$driver_pid" ]; then
    # Only a driver still running when DURATION ran out is stopped here; its SIGTERM status is
    # then expected. A driver that ended earlier keeps its own status.
    if ((s >= DURATION)) && kill -- "-$driver_pid" 2>/dev/null; then stopped=1; fi
    wait "$driver_pid" 2>/dev/null
    driver_status=$?
    # Commands the driver started and left behind belong to its group and end with it.
    kill -- "-$driver_pid" 2>/dev/null
  fi
  local verdict note="missing samples $missing"
  local driver_failed=0
  if [ "$driver_status" -ne 0 ] && ! ((stopped && driver_status == 143)); then
    driver_failed=1
    note="$note; driver exit $driver_status"
  elif [ -n "$driver_pid" ] && ((samples < MIN_SAMPLES)); then
    driver_failed=1
    note="$note; driver ended after $samples samples"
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

# Prints "<samples> <average_kb>" over three samples one second apart, so a single garbage
# collection does not decide. With no sample the line is "0" alone, so `read -r n avg` leaves
# the average empty and a dead process is never read as 0 KB.
settled() {
  local t=0 n=0 i total native
  for i in 1 2 3; do
    read -r total native <<<"$(sample)"
    if [ -n "${total:-}" ]; then t=$((t + total)); n=$((n + 1)); fi
    sleep 1
  done
  if ((n > 0)); then echo "$n $((t / n))"; else echo 0; fi
}

trim_scenario() {
  # A driver that fails has not loaded OCR, so its run cannot show the release.
  local prep=0
  if [ -n "${DRIVER_DIR:-}" ] && [ -x "$DRIVER_DIR/S5.sh" ]; then
    "$DRIVER_DIR/S5.sh" "$SERIAL" "$PKG" || prep=$?
  fi
  local model before critical background n taken=0 pid_before pid_after
  model=$(ocr_model_mb)
  pid_before=$("${A[@]}" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
  read -r n before <<<"$(settled)"
  taken=$((taken + n))
  if [ -z "${before:-}" ]; then
    row S5 "$taken" "" "" "" NO_DATA "process not running"
    echo "S5: process not running"
    over=1
    return
  fi
  local refused=""
  # The system keeps the last trim level of a process and refuses a lower one until the process
  # restarts, so a refusal makes the run void rather than a measurement.
  # `am send-trim-memory` prints nothing when the trim is delivered, so any output (an exception
  # or "Unknown error: failed to set trim level") is a refusal.
  trim() {
    local said
    said=$("${A[@]}" shell am send-trim-memory "$PKG" "$1" 2>&1 | tr -d '\r')
    [ -n "$said" ] && refused="$refused $1"
  }
  # The governor log from this moment is the proof that OCR itself was released: the PSS drop
  # also contains the translation and speech engines that RUNNING_CRITICAL frees. Only a line
  # that names trim level 15 (RUNNING_CRITICAL) counts, so an OCR idle-timer release in the
  # window is never read as the trim's. The window starts at the next whole device second.
  local since clock_ok=1
  since=$("${A[@]}" shell date +%s 2>/dev/null | tr -d '\r')
  # An unread clock would open the window at epoch 1 and take in the whole log buffer.
  if [[ "$since" =~ ^[0-9]+$ ]] && ((since > 0)); then since=$((since + 1)); else clock_ok=0; since=""; fi
  sleep 2
  trim RUNNING_CRITICAL
  sleep 5
  read -r n critical <<<"$(settled)"
  taken=$((taken + n))
  local log released failed
  log=""
  ((clock_ok)) && log=$("${A[@]}" shell logcat -d -T "$since.000" -s EngineMemoryGovernor:I 2>/dev/null)
  released=$(grep -c 'Released \[[^]]*OCR[^]]*\] \[[^]]*\] on trim level 15;' <<<"$log")
  # execute() logs "Released [OCR]" even when releaseOcr() threw, so a failure line voids it.
  failed=$(grep -c 'Releasing OCR failed' <<<"$log")
  # A background trim level is refused for a process in front, so the app goes behind HOME.
  "${A[@]}" shell input keyevent KEYCODE_HOME
  sleep 3
  trim BACKGROUND
  sleep 5
  read -r n background <<<"$(settled)"
  taken=$((taken + n))
  pid_after=$("${A[@]}" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
  local low=$before died=""
  # A process that is gone has no PSS; its absence is never read as a drop. A restarted process
  # starts small, so a changed PID voids every sample after the first.
  [ -z "${critical:-}" ] && died="$died RUNNING_CRITICAL"
  [ -z "${background:-}" ] && died="$died BACKGROUND"
  [ -n "${critical:-}" ] && ((critical < low)) && low=$critical
  [ -n "${background:-}" ] && ((background < low)) && low=$background
  [ -z "$died" ] && [ "$pid_before" != "$pid_after" ] && died=" restart (pid ${pid_before:-none} -> ${pid_after:-none})"
  local drop_kb=$((before - low))
  local need=0
  [ -n "$model" ] && need=$(awk -v m="$model" 'BEGIN { printf "%d", m * 1024 * 0.8 }')
  local verdict=OK
  if ((prep != 0)); then
    verdict=DRIVER_FAILED
    over=1
  elif ((!clock_ok)); then
    verdict=NO_CLOCK
    over=1
  elif [ -n "$refused" ]; then
    verdict=NOT_SENT
    over=1
  elif [ -n "$died" ]; then
    verdict=PROCESS_DIED
    over=1
  elif ((need <= 0)); then
    verdict=NO_MODEL_SIZE
    over=1
  elif ((released == 0)); then
    verdict=NO_OCR_RELEASE
    over=1
  elif ((failed > 0)); then
    verdict=OCR_RELEASE_FAILED
    over=1
  elif ((drop_kb < need)); then
    verdict=SHORT
    over=1
  fi
  local note="refused:${refused:- none}; no process after:${died:- none}; before $(mb $before) MB; after RUNNING_CRITICAL $(mb_or_none "${critical:-}"); after BACKGROUND $(mb_or_none "${background:-}"); drop $(mb $drop_kb) MB; OCR models ${model:-unknown} MB; need $(mb $need) MB; governor OCR release lines $released, failed $failed"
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
