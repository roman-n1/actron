#!/usr/bin/env bash
set -euo pipefail

# The existing lifecycle suite builds both APKs but can uninstall its test package.
# Never address a personal device or report the temporary pairing code.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
adb install -r examples/weather/androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
adb shell pm list instrumentation | grep -F 'actron.example.weather.test/androidx.test.runner.AndroidJUnitRunner'
evidence=examples/weather/debugTools/build/reports/usb-handoff
mkdir -p "$evidence"
ACTRON_WEATHER_USB_E2E=1 ./gradlew :weather:debugTools:jvmTest --rerun \
  --tests '*DeveloperWeatherAndroidHandoffTest' --max-workers=2 --no-parallel --console=plain |
  tee "$evidence/receiver.log"
report=examples/weather/debugTools/build/test-results/jvmTest/TEST-actron.example.weather.app.debug.DeveloperWeatherAndroidHandoffTest.xml
python3 - "$report" <<'PYTHON'
import sys
import xml.etree.ElementTree as ET

suite = ET.parse(sys.argv[1]).getroot()
cases = suite.findall("testcase")
assert len(cases) == 1 and not any(child.tag in {"failure", "error", "skipped"} for child in cases[0]), "Handoff test did not pass"
assert "Weather emulator handoff opened the exact redacted Retry graph" in "\n".join(node.text or "" for node in suite.iter("system-out"))
print("Weather emulator handoff opened the exact redacted Retry graph")
PYTHON

ACTRON_WEATHER_PROTECTED_ANDROID_E2E=1 ./gradlew :weather:debugTools:jvmTest --rerun \
  --tests '*DeveloperWeatherProtectedAndroidTest.actualAndroidProviderRequiresIndependentOwnerApprovalAcrossTheProtectedTunnel' \
  --tests '*DeveloperWeatherProtectedAndroidTest.actualAndroidDisplaySnapshotCarriesRedactedCommittedGraph' --max-workers=2 --no-parallel --console=plain |
  tee "$evidence/protected-viewer.log"
report=examples/weather/debugTools/build/test-results/jvmTest/TEST-actron.example.weather.app.debug.DeveloperWeatherProtectedAndroidTest.xml
python3 - "$report" <<'PY'
import sys
import xml.etree.ElementTree as ET

suite = ET.parse(sys.argv[1]).getroot()
cases = suite.findall("testcase")
expected = {
    "actualAndroidProviderRequiresIndependentOwnerApprovalAcrossTheProtectedTunnel",
    "actualAndroidDisplaySnapshotCarriesRedactedCommittedGraph",
}
assert len(cases) == 2 and {case.attrib["name"].split("[")[0] for case in cases} == expected
assert not any(child.tag in {"failure", "error", "skipped"} for case in cases for child in case), "Protected observation tests did not pass"
assert "Actual Android CitySearch follows explicit consent over mutually authenticated adb reverse" in "\n".join(node.text or "" for node in suite.iter("system-out"))
print("Actual Android CitySearch follows explicit consent over mutually authenticated adb reverse")
assert "Actual Android CitySearch sends a redacted committed display graph after fresh consent" in "\n".join(node.text or "" for node in suite.iter("system-out"))
print("Actual Android CitySearch sends a redacted committed display graph after fresh consent")
PY
