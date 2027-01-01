# Parse the two-line Python profile protocol identically in Git Bash and Unix shells.
select_headless_consumer() {
  local target=$1 config=$2 extra=""
  config=${config//$'\r'/}
  { read -r publication execution extra; read -ra HEADLESS_MODULES; } <<< "$config"
  if [[ -z "$publication" || -n "$extra" || ${#HEADLESS_MODULES[@]} -eq 0 ]]; then
    printf 'Invalid headless consumer profile for %s\n' "$target" >&2
    return 1
  fi
  case "$execution" in
    test) TASKS=(":headless:${target}Test") ;;
    compile) TASKS=(":headless:compileTestKotlin$publication") ;;
    *) printf 'Invalid headless execution mode for %s: %q\n' "$target" "$execution" >&2; return 1 ;;
  esac
}
