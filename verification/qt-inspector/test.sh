#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "$0")"
output=$(mktemp -d)
trap 'rm -rf -- "$output"' EXIT
read -r -a flags <<< "${ACTRON_QT_CFLAGS:-$(pkg-config --cflags Qt5Core)}"
read -r -a libs <<< "${ACTRON_QT_LIBS:-$(pkg-config --libs Qt5Core)}"
"${MOC:-moc}" InspectorAdapter.h -o "$output/moc_InspectorAdapter.cpp"
"${CXX:-c++}" -std=c++17 -Wall -Wextra -Werror -fPIC -I. "${flags[@]}" \
    InspectorAdapter.cpp test.cpp "$output/moc_InspectorAdapter.cpp" "${libs[@]}" -o "$output/test"
"$output/test"
