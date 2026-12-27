#!/usr/bin/env bash
# Host Node-API contract, not ArkUI or OHOS execution.
set -euo pipefail

: "${NODE_HEADERS:?Set NODE_HEADERS to the matching Node.js header directory}"
here=$(cd -- "$(dirname -- "$0")" && pwd)
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
"${CC:-cc}" -std=c17 -Wall -Wextra -Werror -pedantic -pthread -fPIC -shared \
    -DNAPI_VERSION=8 -DACTRON_NODE_HOST_TEST -I"$NODE_HEADERS" \
    "$here/bridge.c" "$here/contract-test.c" -o "$scratch/actron_observed.node"
"${NODE:-node}" "$here/contract-test.cjs" "$scratch/actron_observed.node"
ACTRON_HOST_TEARDOWN=1 "${NODE:-node}" "$here/teardown-test.cjs" "$scratch/actron_observed.node"

if [[ -n "${ACTRON_OBSERVED_LINUX_CORE:-}" ]]; then
    core=$ACTRON_OBSERVED_LINUX_CORE
    [[ "$core" == /* && -s "$core" ]]
    "${CC:-cc}" -std=c17 -Wall -Wextra -Werror -pedantic -pthread -fPIC -shared \
        -DNAPI_VERSION=8 -DACTRON_NODE_HOST_TEST -I"$NODE_HEADERS" \
        "$here/bridge.c" "$core" -Wl,-rpath,"$(dirname -- "$core")" -o "$scratch/actron_observed_real.node"
    "${NODE:-node}" "$here/contract-test.cjs" "$scratch/actron_observed_real.node" real
fi
