#!/usr/bin/env bash
set -euo pipefail

# Run only on an isolated emulator: this clears Weather's app data.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
package=actron.example.weather
activity="$package/actron.example.weather.android.MainActivity"
query=${1:-"ActronSavedState${RANDOM}${RANDOM}"}
expected=${2:-}
fixture=${3:-off}
[[ "$fixture" == off || "$fixture" == retry ]]
[[ "$query" =~ ^[a-zA-Z0-9]+$ ]]
xml=$(mktemp)
trap 'rm -f "$xml"' EXIT

open_weather() {
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n "$activity"
}

weather_pid() {
  adb shell pidof "$package" 2>/dev/null | tr -d '\r' || true
}

read_ui() {
  adb shell rm -f /data/local/tmp/actron-weather-restore.xml &&
    adb shell uiautomator dump /data/local/tmp/actron-weather-restore.xml >/dev/null &&
    adb exec-out cat /data/local/tmp/actron-weather-restore.xml >"$xml"
}

wait_for_ui() {
  local mode=$1
  for ((attempt=1; attempt<=15; attempt++)); do
    if read_ui && python3 - "$xml" "$package" "$mode" "$query" "$expected" 2>/dev/null <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

xml, package, mode, query, expected = sys.argv[1:]
nodes = [node.attrib for node in ET.parse(xml).iter("node") if node.get("package") == package]
field = next(node for node in nodes if node["class"] == "android.widget.EditText")
if mode in {"locate", "retry"}:
    if mode == "retry":
        assert field["text"] == query
        assert any(node["text"] == "Could not load cities. Try again." for node in nodes)
        row = next(node for node in nodes if node["text"] == "Retry")
    else:
        row = field
    left, top, right, bottom = map(int, re.findall(r"\d+", row["bounds"]))
    print((left + right) // 2, (top + bottom) // 2)
else:
    # Text alone could come from Compose's saved field. Require a terminal result
    # from the restored machine too; a fresh Idle machine shows the search hint.
    assert field["text"] == query
    terminal = {"No cities found", "Could not load cities. Try again."}
    if expected:
        terminal = {expected}
    print(next(node["text"] for node in nodes if node["text"] in terminal))
PY
    then return 0; fi
    sleep 1
  done
  echo "Weather UI did not reach $mode" >&2
  cat "$xml" >&2
  return 1
}

adb shell pm clear "$package"
open_weather
read -r x y < <(wait_for_ui locate)
adb shell input tap "$x" "$y"
adb shell input text "$query"
if [[ "$fixture" == retry ]]; then
  read -r x y < <(wait_for_ui retry)
  echo 'first=Could not load cities. Try again.'
  adb shell input tap "$x" "$y"
fi
before=$(wait_for_ui settled)

previous=$(weather_pid)
[[ "$previous" =~ ^[0-9]+$ ]]
if [[ "$fixture" == retry ]]; then
  calls=$(adb logcat --pid="$previous" -d -v raw -s ActronWeatherFixture:I | grep -E '^(startup|search)=[0-9]+$')
  [[ "$calls" == $'startup=0\nsearch=1\nsearch=2' ]]
  printf '%s\n' "$calls"
fi
adb shell input keyevent KEYCODE_HOME
for ((attempt=1; attempt<=12; attempt++)); do
  # Unlike force-stop, am kill only kills background processes and retains the task.
  adb shell am kill "$package"
  if [[ -z "$(weather_pid)" ]]; then break; fi
  sleep 1
done
[[ -z "$(weather_pid)" ]] || { echo "Original Weather process still running: $previous" >&2; exit 1; }

open_weather
current=$(weather_pid)
[[ "$current" =~ ^[0-9]+$ && "$current" != "$previous" ]]
after=$(wait_for_ui settled)
if [[ "$fixture" == retry ]]; then
  calls=$(adb logcat --pid="$current" -d -v raw -s ActronWeatherFixture:I | grep -E '^(startup|search)=[0-9]+$')
  [[ "$calls" == 'startup=2' ]]
  echo 'restoredCalls=2'
fi
if [[ -n "$expected" && "$before" != "$after" ]]; then
  printf 'Weather search changed on restart: %s -> %s\n' "$before" "$after" >&2
  exit 1
fi
printf 'query=%s\nbefore=%s\nafter=%s\n' "$query" "$before" "$after"
echo "Weather restored its search from saved state in a new Android process: $previous -> $current"
