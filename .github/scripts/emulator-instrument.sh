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

# Some tests resize the display to model other devices and reset it themselves; a crashed run
# could leave it resized, so it is reset after every run. A failed reset never fails the gate.
reset_display() {
  adb shell wm size reset || true
  adb shell wm density reset || true
}

# Fails unless the output reports at least one passing test and holds no failure marker, so a
# filter that matches nothing cannot pass as `OK (0 tests)`.
gate() {
  local name="$1" out="$2"
  if ! grep -qE 'OK \([1-9][0-9]* tests?\)' "$out" \
     || grep -q 'FAILURES!!!' "$out" \
     || grep -q 'INSTRUMENTATION_FAILED' "$out" \
     || grep -q 'Process crashed' "$out"; then
    echo "GATE FAILED: $name"
    status=1
  else
    echo "GATE PASSED: $name"
  fi
}

adb logcat -c
adb shell am instrument -w -r -e package dev.davidv.translator.library "$RUNNER" \
  | tee "$REPORT_DIR/instrument-library.txt"
reset_display
adb logcat -d > "$REPORT_DIR/logcat-library.txt" || true
gate library "$REPORT_DIR/instrument-library.txt"

adb logcat -c
adb shell am instrument -w -r -e class dev.davidv.translator.ExampleInstrumentedTest "$RUNNER" \
  | tee "$REPORT_DIR/instrument-example.txt"
reset_display
adb logcat -d > "$REPORT_DIR/logcat-example.txt" || true
gate example "$REPORT_DIR/instrument-example.txt"

# Upstream translation, sharing, dictionary, detection and UI-export suites. They need the
# pinned model files from .github/test-assets.txt, which the build job packages into the
# androidTest APK.
UPSTREAM_GATED=(
  dev.davidv.translator.ShareIntentInstrumentedTest
  dev.davidv.translator.ImageShareIntentInstrumentedTest
  dev.davidv.translator.AidlTranslationServiceInstrumentedTest
  dev.davidv.translator.DictionaryUsageInstrumentedTest
  dev.davidv.translator.LanguageDetectionInstrumentedTest
  dev.davidv.translator.uiexport.UiExportInstrumentedTest
)
adb logcat -c
adb shell am instrument -w -r -e class "$(IFS=,; echo "${UPSTREAM_GATED[*]}")" "$RUNNER" \
  | tee "$REPORT_DIR/instrument-upstream.txt"
reset_display
adb logcat -d > "$REPORT_DIR/logcat-upstream.txt" || true
gate upstream "$REPORT_DIR/instrument-upstream.txt"

# Informational baseline of the full upstream androidTest package; never affects the exit status
# and is bounded so a hung upstream test cannot consume the job's time budget.
timeout 900 adb shell am instrument -w -r "$RUNNER" | tee "$REPORT_DIR/instrument-baseline-all.txt" || true
reset_display
echo "Baseline run finished (informational only)."

exit "$status"
