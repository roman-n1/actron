#!/usr/bin/env bash
set -euo pipefail

# Existing lifecycle suite installs the ordinary debug and androidTest APKs.
# Never address a personal device or report the temporary pairing code.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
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
