#!/usr/bin/env bash
# Installs the debug and androidTest APKs on the running emulator and runs the gating
# instrumentation suites. `am instrument` exits 0 even when tests fail, so each run's output
# is checked for an explicit success marker and for failure markers.
set -uo pipefail

APK_DIR="${APK_DIR:-emu-apks}"
REPORT_DIR="${REPORT_DIR:-emulator-reports}"
RUNNER="dev.aliemree.okumahane.test/androidx.test.runner.AndroidJUnitRunner"
mkdir -p "$REPORT_DIR"

app_apk=$(ls "$APK_DIR"/full/debug/*x86_64*.apk 2>/dev/null | head -n 1)
test_apk=$(ls "$APK_DIR"/androidTest/full/debug/*.apk 2>/dev/null | head -n 1)
if [ -z "$app_apk" ] || [ -z "$test_apk" ]; then
  echo "APK missing: app='$app_apk' test='$test_apk'"
  find "$APK_DIR" -name '*.apk'
  exit 1
fi

adb install -r "$app_apk" || exit 1
adb install -r "$test_apk" || exit 1

status=0

# Fails unless the output holds the success marker and no failure marker.
gate() {
  local name="$1" out="$2"
  if ! grep -q 'OK (' "$out" \
     || grep -q 'FAILURES!!!' "$out" \
     || grep -q 'INSTRUMENTATION_FAILED' "$out" \
     || grep -q 'Process crashed' "$out"; then
    echo "GATE FAILED: $name"
    status=1
  else
    echo "GATE PASSED: $name"
  fi
}

adb shell am instrument -w -r -e package dev.davidv.translator.library "$RUNNER" \
  | tee "$REPORT_DIR/instrument-library.txt"
gate library "$REPORT_DIR/instrument-library.txt"

adb shell am instrument -w -r -e class dev.davidv.translator.ExampleInstrumentedTest "$RUNNER" \
  | tee "$REPORT_DIR/instrument-example.txt"
gate example "$REPORT_DIR/instrument-example.txt"

# Informational baseline of the full upstream androidTest package; never affects the exit status.
adb shell am instrument -w -r "$RUNNER" | tee "$REPORT_DIR/instrument-baseline-all.txt" || true
echo "Baseline run finished (informational only)."

exit "$status"
