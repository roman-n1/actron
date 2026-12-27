#!/usr/bin/env bash
set -euo pipefail

adapter=$(cd -- "$(dirname -- "$0")" && pwd)
core=$(realpath -- "${1:?Pass the Actron checkout containing HistorySelection}")
deps=$(realpath -- "${2:?Pass the pinned Linux Native dependencies directory}")
recording=$(realpath -- "${3:?Pass the generated portable Weather Retry fixture}")
: "${KONANC:?Set KONANC to the matching Kotlin/Native compiler}"
export COROUTINES_KLIB="$deps/kotlinx-coroutines-core-linuxx64.klib"
export ATOMICFU_KLIB="$deps/atomicfu-linuxx64.klib"

cd "$core"
bash verification/native-host/compile.sh linux_x64
out="$core/build/native-host/linux_x64"
libraries=(-library "$out/actron-statechart.klib" -library "$COROUTINES_KLIB" -library "$ATOMICFU_KLIB")
libraries+=(-library "$deps/kotlinx-serialization-core-linuxx64.klib" -library "$deps/kotlinx-serialization-json-linuxx64.klib")
for module in actron-persistence actron-timetravel; do
    mapfile -t sources < <(find "$module/src/commonMain/kotlin" -type f -name '*.kt' | LC_ALL=C sort)
    "$KONANC" -target linux_x64 -produce library \
        -Xplugin="$deps/kotlin-serialization-compiler-plugin-embeddable.jar" \
        "${libraries[@]}" -o "$out/$module" "${sources[@]}"
    libraries+=(-library "$out/$module.klib")
done
"$KONANC" -target linux_x64 -produce dynamic "${libraries[@]}" \
    -o "$out/libactron_qt_inspector" "$adapter/NativeInspector.kt"

# Verify the C ABI without Qt, and compile the same shim into the real host.
"${CC:-cc}" -std=c17 -Wall -Wextra -Werror -I"$adapter" \
    "$adapter/InspectorNative.c" "$adapter/native-boundary-test.c" -o "$out/native-boundary-test"
"$out/native-boundary-test"
"${CC:-cc}" -std=c17 -Wall -Wextra -Werror -fPIC -I"$adapter" \
    -c "$adapter/InspectorNative.c" -o "$out/InspectorNative.o"

read -r -a flags <<< "$(pkg-config --cflags Qt5Quick Qt5Test)"
read -r -a libs <<< "$(pkg-config --libs Qt5Quick Qt5Test)"
moc "$adapter/InspectorAdapter.h" -o "$out/moc_InspectorAdapter.cpp"
"${CXX:-c++}" -std=c++17 -Wall -Wextra -Werror -fPIC -I"$adapter" "${flags[@]}" \
    "$adapter/InspectorAdapter.cpp" "$adapter/native-test.cpp" "$out/moc_InspectorAdapter.cpp" "$out/InspectorNative.o" \
    "${libs[@]}" -L"$out" '-Wl,-rpath,$ORIGIN' -lactron_qt_inspector -o "$out/qt-native-inspector"
# The canonical export checks its last frame against the actual Compose preview.
# Python preserves the Kotlin Long exactly and emits it as an opaque string.
python3 - "$recording" "$out/weather-expectation.json" <<'PYTHON'
import json
import sys
from pathlib import Path

recording = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
frame = recording["entries"][-1]
assert type(frame["id"]) is int and isinstance(frame["snapshot"], dict) and frame["snapshot"]
expectation = {"id": str(frame["id"]), "snapshot": frame["snapshot"]}
Path(sys.argv[2]).write_text(json.dumps(expectation), encoding="utf-8")
PYTHON
QT_QPA_PLATFORM=offscreen QT_QUICK_BACKEND=software \
    "$out/qt-native-inspector" "$recording" "$out/weather-expectation.json" "$adapter/InspectorSmoke.qml"
echo "Qt Quick + Actron native: adjacent string IDs, rejected rounded numeric ID, and Compose-checked Weather Retry select/live/re-preview passed"
