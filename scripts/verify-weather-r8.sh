#!/usr/bin/env bash
set -euo pipefail

# This clears Weather's data and temporarily changes connectivity. Never use a personal device.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
app=examples/weather/androidApp
evidence="${1:-$app/build/reports/r8-parity}"
fixture="${2:-off}"
[[ "$fixture" == off || "$fixture" == retry ]]
mkdir -p "$evidence"
git rev-parse HEAD > "$evidence/checkout.sha"
mapping="$app/build/outputs/mapping/release/mapping.txt"
apk="$app/build/outputs/apk/release/androidApp-release.apk"
query="ActronR8Parity${RANDOM}${RANDOM}"
expected="Could not load cities. Try again."
if [[ "$fixture" == retry ]]; then
  query="Lisb"
  expected="Lisbon"
fi
airplane=$(adb shell settings get global airplane_mode_on | tr -d '\r')
[[ "$airplane" == 0 || "$airplane" == 1 ]]
# Airplane mode does not necessarily turn off Wi-Fi on current Android. Preserve both settings.
wifi=$(adb shell settings get global wifi_on | tr -d '\r')
[[ "$wifi" =~ ^[0-3]$ ]]
restore_connectivity() {
  if [[ "$airplane" == 0 ]]; then
    adb shell cmd connectivity airplane-mode disable
  else
    adb shell cmd connectivity airplane-mode enable
  fi
  if [[ "$wifi" == 1 || "$wifi" == 2 ]]; then
    adb shell svc wifi enable
  else
    adb shell svc wifi disable
  fi
}
trap restore_connectivity EXIT
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable

for mode in plain minified; do
  # Derive evidence from this run even if these outputs exist from an earlier build.
  rm -f "$apk"
  if [[ "$mode" == minified ]]; then
    rm -f "$mapping"
  fi
  ./gradlew :weather:androidApp:assembleRelease -Pactron.weather.verifyRelease="$mode" \
    -Pactron.weather.verifyCitySearch="$fixture" --max-workers=2 --no-parallel --console=plain |
    tee "$evidence/$mode-build.log"
  python3 - "$apk" <<'PY' > "$evidence/$mode-apk.sha256"
import hashlib
import sys

with open(sys.argv[1], "rb") as apk:
    digest = hashlib.sha256()
    for block in iter(lambda: apk.read(1024 * 1024), b""):
        digest.update(block)
print(digest.hexdigest())
PY
  if [[ "$mode" == plain && "$fixture" == off ]]; then
    bash scripts/verify-weather-usb-packaging.sh "$app/build/outputs/apk/debug/androidApp-debug.apk" "$apk"
  fi
  if [[ "$mode" == minified ]]; then
    cp "$mapping" "$evidence/mapping.txt"
    python3 - "$evidence/mapping.txt" "$fixture" <<'PY' | tee "$evidence/renamed-classes.txt"
import re
import sys
from pathlib import Path

lines = Path(sys.argv[1]).read_text().splitlines()
mapping = dict(match.groups() for line in lines if (match := re.fullmatch(r"(\S+) -> (\S+):", line)))
prefix = "actron.example.weather.feature.cities.presentation."
names = ["CitySearchAction$Failed", "CitySearchState$Error"]
if sys.argv[2] == "retry":
    names += ["CitySearchAction$Found", "CitySearchState$Success"]
for name in names:
    original = prefix + name
    renamed = mapping.get(original)
    if not renamed or renamed == original:
        raise SystemExit(f"R8 did not rename the exercised class {original}: {renamed}")
    print(f"{original} -> {renamed}")
PY
  fi
  adb install -r "$apk"
  # Both are release APKs from this checkout; signing is identical, only minification differs.
  # A matching terminal state after am kill requires the real machine, not just restored text.
  bash scripts/verify-weather-process-restore.sh "$query" "$expected" "$fixture" |
    tee "$evidence/$mode-device.log"
  grep -E '^(query|first|before|after|startup|search|restoredCalls)=' "$evidence/$mode-device.log" > "$evidence/$mode-observable.txt"
done

if cmp -s "$evidence/plain-apk.sha256" "$evidence/minified-apk.sha256"; then
  echo "Plain and R8 checks must install different APKs" >&2
  exit 1
fi
diff -u "$evidence/plain-observable.txt" "$evidence/minified-observable.txt"
echo "Weather plain and R8 releases reached and restored the same City Search result"
