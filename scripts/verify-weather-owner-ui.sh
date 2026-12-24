#!/usr/bin/env bash
set -euo pipefail

# This demo is packaged only after the normal debug/release exclusion checks have passed.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
./gradlew :weather:androidApp:assembleDebug :weather:androidApp:assembleDebugAndroidTest \
  -Pactron.weather.protectedOwnerDemo=on --max-workers=2 --no-parallel --console=plain
adb install -r examples/weather/androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb install -r examples/weather/androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
evidence=examples/weather/debugTools/build/reports/protected-owner-ui
mkdir -p "$evidence"
# Retain the native synthetic-owner diagnostics and exact XML even on failure. Never
# collect other device logs, raw credentials, coordinates, or application payloads.
rc=0
ACTRON_WEATHER_OWNER_UI_E2E=1 ./gradlew :weather:debugTools:jvmTest --rerun \
  --tests '*DeveloperWeatherProtectedAndroidTest.actualAndroidOwnerUiApprovesEachConnectionAndClosesOnBackground' --max-workers=2 --no-parallel --console=plain | tee "$evidence/receiver.log" || rc=$?
adb logcat -d -s ActronOwnerDemo:I '*:S' > "$evidence/owner-device.log" || true
report=examples/weather/debugTools/build/test-results/jvmTest/TEST-actron.example.weather.app.debug.DeveloperWeatherProtectedAndroidTest.xml
if [[ -f "$report" ]]; then cp "$report" "$evidence/owner-ui.xml"; fi
if (( rc != 0 )); then
  cat "$evidence/owner-device.log"
  exit "$rc"
fi
python3 - "$report" <<'PY'
import sys
import xml.etree.ElementTree as ET
suite = ET.parse(sys.argv[1]).getroot()
cases = suite.findall("testcase")
assert len(cases) == 1 and cases[0].attrib["name"].split("[")[0] == "actualAndroidOwnerUiApprovesEachConnectionAndClosesOnBackground"
assert not any(c.tag in {"failure", "error", "skipped"} for c in cases[0])
marker = "Actual Android owner UI grants fresh consent and closes the authorized protected connection on background"
assert marker in "\n".join(node.text or "" for node in suite.iter("system-out"))
print(marker)
PY
