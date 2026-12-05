#!/usr/bin/env bash
set -euo pipefail

# Run only on an isolated emulator: this clears Weather's app data.
[[ "$(adb get-serialno)" == emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
package=actron.example.weather
activity="$package/actron.example.weather.android.MainActivity"
query="ActronSavedState${RANDOM}${RANDOM}"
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
    if read_ui && python3 - "$xml" "$package" "$mode" "$query" 2>/dev/null <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

xml, package, mode, query = sys.argv[1:]
nodes = [node.attrib for node in ET.parse(xml).iter("node") if node.get("package") == package]
field = next(node for node in nodes if node["class"] == "android.widget.EditText")
if mode == "locate":
    left, top, right, bottom = map(int, re.findall(r"\d+", field["bounds"]))
    print((left + right) // 2, (top + bottom) // 2)
else:
    # Text alone could come from Compose's saved field. Require a terminal result
    # from the restored machine too; a fresh Idle machine shows the search hint.
    assert field["text"] == query
    assert any(node["text"] in {"No cities found", "Could not load cities. Try again."} for node in nodes)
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
wait_for_ui settled

previous=$(weather_pid)
[[ "$previous" =~ ^[0-9]+$ ]]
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
wait_for_ui settled
echo "Weather restored its search from saved state in a new Android process: $previous -> $current"
