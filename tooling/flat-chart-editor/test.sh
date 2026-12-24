#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")" && pwd)
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT

javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d "$classes" "$root"/src/*.java "$root"/test/*.java
java -Djava.awt.headless=true -cp "$classes" actron.flat.editor.FlatChartTest "$@"
