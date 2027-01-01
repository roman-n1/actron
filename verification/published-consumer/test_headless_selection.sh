# Run in Bash (or source in an isolated subshell of the consumer wrapper).
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
source "$ROOT/scripts/published-consumer-headless.sh"

check_selection() {
  local target=$1 config=$2 expected_task=$3 expected_modules=$4
  select_headless_consumer "$target" "$config"
  if [[ ${#TASKS[@]} -ne 1 || ${TASKS[0]} != "$expected_task" || ${HEADLESS_MODULES[*]} != "$expected_modules" ]]; then
    printf 'Wrong selection for %s: %s / %s\n' "$target" "${TASKS[*]}" "${HEADLESS_MODULES[*]}" >&2
    return 1
  fi
}

check_selection mingwX64 $'MingwX64 test\r\nactron-statechart actron-test\r' ':headless:mingwX64Test' 'actron-statechart actron-test'
check_selection linuxArm64 $'LinuxArm64 compile\nactron-statechart' ':headless:compileTestKotlinLinuxArm64' 'actron-statechart'
if select_headless_consumer mingwX64 $'MingwX64 unexpected\nactron-statechart'; then
  printf 'Unknown headless execution mode was accepted\n' >&2
  exit 1
fi
printf 'Headless profile selection verified: 3 cases\n'
