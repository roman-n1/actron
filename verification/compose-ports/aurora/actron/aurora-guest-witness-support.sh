# Sourced only by the isolated guest witness and local fake-CLI tests.
# The caller owns a fresh canonical work directory and a separate evidence directory.

# Never export raw vendor profiles, keys or environment. Logs are bounded and
# sanitized diagnostic excerpts. Named evidence uses these excerpts, except the
# exact architecture literal verified byte-for-byte before publication.
safe_log() {
    python3 - "$1" "$2" "$3" "$4" <<'PY'
import os
import re
import stat
import sys
from pathlib import Path

source, destination = map(Path, sys.argv[1:3])
limit, mode = int(sys.argv[3]), sys.argv[4]
sensitive = re.compile(
    r"password|passphrase|access.?token|refresh.?token|\btoken\b|secret|credential|"
    r"private.?key|authorization|cookie|api.?key|ssh-rsa|ssh-ed25519|-----BEGIN|-----END",
    re.I,
)
with os.fdopen(os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
    info = os.fstat(stream.fileno())
    if not stat.S_ISREG(info.st_mode):
        raise ValueError("diagnostic input is not a regular file")
    tail_truncated = mode == "tail" and info.st_size > limit
    if tail_truncated:
        stream.seek(-limit, os.SEEK_END)
    raw = stream.read(limit)
if tail_truncated:
    raw = raw.partition(b"\n")[2]
lines = []
inside_pem = False
for line in raw.decode("utf-8", errors="replace").splitlines():
    if "-----BEGIN" in line:
        inside_pem = True
    if inside_pem:
        lines.append("[redacted diagnostic line]")
        if "-----END" in line:
            inside_pem = False
        continue
    # Also discard standalone encoded key-like material if a bounded tail
    # begins inside a PEM block rather than at its BEGIN marker.
    if sensitive.search(line) or re.fullmatch(r"[A-Za-z0-9+/=]{12,}", line.strip()):
        lines.append("[redacted diagnostic line]")
    else:
        lines.append("".join(c if c.isprintable() or c == "\t" else "?" for c in line))
marker = b"[bounded diagnostic excerpt]\n"
content = ("\n".join(lines) + ("\n" if lines else "")).encode("utf-8")
if info.st_size > limit or len(content) > limit:
    content = marker + content[:max(0, limit - len(marker))]
# Drop any partial UTF-8 code point left by the byte limit.
destination.write_bytes(content[:limit].decode("utf-8", errors="ignore").encode("utf-8"))
PY
}

record_status() {
    # No command arguments, process environments or credentials in this ledger.
    printf '%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$4" "$5" >> "$out/phase-status.tsv"
}

run_capture() {
    local step="$1" seconds="$2" limit="$3" command_rc result_rc stdout_size stderr_size
    shift 3
    [[ "$step" =~ ^[a-zA-Z0-9._-]+$ ]] || return 70
    mkdir -p "$work/capture" || return 70
    local stdout="$work/capture/$step.stdout" stderr="$work/capture/$step.stderr"
    if timeout -k 2 "$seconds" "$@" > "$stdout" 2> "$stderr"; then
        command_rc=0
    else
        command_rc=$?
    fi
    result_rc="$command_rc"
    stdout_size=$(wc -c < "$stdout") || return 70
    stderr_size=$(wc -c < "$stderr") || return 70
    # Preserve the command's nonzero exit; successful truncated evidence must
    # fail closed instead of being accepted from a matching prefix.
    if (( result_rc == 0 && (stdout_size > limit || stderr_size > limit) )); then
        result_rc=125
    fi
    safe_log "$stdout" "$out/$step.stdout" "$limit" head || { (( result_rc != 0 )) || result_rc=70; }
    safe_log "$stderr" "$out/$step.stderr" "$limit" head || { (( result_rc != 0 )) || result_rc=70; }
    record_status "$step" "$command_rc" "$result_rc" "$stdout_size" "$stderr_size" || return 70
    return "$result_rc"
}

# Accept only a successful exact architecture response, not an ADT exit code,
# partial prefix, whitespace, stale stdout, or a successful empty probe.
wait_for_guest_arch() {
    local budget="$1" interval="$2" attempt=0 step remaining limit
    local deadline=$((SECONDS + budget))
    [[ ! -e "$out/guest-arch.txt" ]] || return 70
    while (( SECONDS < deadline )); do
        attempt=$((attempt + 1))
        printf -v step 'guest-arch-attempt-%03d' "$attempt"
        remaining=$((deadline - SECONDS))
        limit=8
        (( remaining >= limit )) || limit="$remaining"
        if run_capture "$step" "$limit" 4096 "$adt" device exec -d "$name" -- uname -m; then
            local raw="$work/capture/$step.stdout"
            if cmp -s "$raw" <(printf 'x86_64\n') || cmp -s "$raw" <(printf 'x86_64'); then
                # A probe that returns after the budget cannot establish readiness.
                (( SECONDS < deadline )) || break
                cp "$raw" "$out/guest-arch.txt" || return 70
                record_status guest-boot 0 0 "$(wc -c < "$raw")" 0 || return 70
                return 0
            fi
        fi
        remaining=$((deadline - SECONDS))
        (( remaining > 0 )) || break
        limit="$interval"
        (( remaining >= limit )) || limit="$remaining"
        sleep "$limit"
    done
    record_status guest-boot 124 124 0 0 || return 70
    echo 'Guest did not provide exact x86_64 identity within the bounded boot window.' >&2
    return 124
}

# Only signal executables whose currently resolved /proc identity is located
# inside this unique extracted work directory. Never match by process name,
# an unverified PID list, command line, or another runner's processes.
owned_vendor_executable() {
    local path
    [[ "$1" =~ ^[0-9]+$ ]] || return 1
    path=$(readlink "/proc/$1/exe" 2>/dev/null) || return 1
    [[ "$path" == "$work/"* ]] || return 1
    printf '%s\n' "${path#"$work"/}"
}

owned_vendor_pids() {
    local path pid
    for path in /proc/[0-9]*/exe; do
        pid="${path#/proc/}"
        pid="${pid%/exe}"
        if owned_vendor_executable "$pid" >/dev/null; then printf '%s\n' "$pid"; fi
    done
    return 0
}

signal_owned_vendor() {
    # Linux pidfd prevents a selected PID being recycled between ownership
    # confirmation and the actual signal. No process group or name matching.
    python3 - "$work" "$1" "$2" <<'PY'
import os
import signal
import sys
from pathlib import Path

work, pid, name = Path(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
try:
    descriptor = os.pidfd_open(pid)
except ProcessLookupError:
    raise SystemExit(0)
try:
    process = Path("/proc") / str(pid)
    try:
        executable = Path(os.readlink(process / "exe"))
        owner = process.stat().st_uid
    except (FileNotFoundError, ProcessLookupError):
        raise SystemExit(0)
    if owner != os.getuid() or not executable.is_relative_to(work):
        raise SystemExit(0)
    try:
        signal.pidfd_send_signal(descriptor, getattr(signal, "SIG" + name))
    except ProcessLookupError:
        pass
finally:
    os.close(descriptor)
PY
}

reap_vendor() {
    local signal pid exe attempt pids failed=0
    for signal in TERM KILL; do
        pids=$(owned_vendor_pids)
        [[ -n "$pids" ]] || return "$failed"
        while IFS= read -r pid; do
            if exe=$(owned_vendor_executable "$pid"); then
                printf '%s\t%s\t%q\n' "$signal" "$pid" "$exe" >> "$out/cleanup-processes.tsv" || failed=1
                signal_owned_vendor "$pid" "$signal" || failed=1
            fi
        done <<< "$pids"
        for attempt in 1 2 3 4; do
            [[ -n "$(owned_vendor_pids)" ]] || return "$failed"
            sleep 1
        done
    done
    [[ -z "$(owned_vendor_pids)" ]] || failed=1
    return "$failed"
}

active_app_job() {
    # Query jobs directly; wrapping two jobs builtins in a piped subshell
    # loses the parent's job table in Bash.
    if jobs -pr | grep -Fxq "$app_pid"; then return 0; fi
    jobs -ps | grep -Fxq "$app_pid"
}

owned_app_child() {
    local parent
    [[ "$app_pid" =~ ^[0-9]+$ ]] || return 1
    active_app_job || return 1
    parent=$(ps -o ppid= -p "$app_pid" 2>/dev/null | tr -d ' ') || return 1
    [[ "$parent" == "$$" ]]
}

reap_app_child() {
    local attempt
    [[ -n "$app_pid" ]] || return 0
    # Verify both the shell job table and direct parent identity; a stopped
    # timeout child is still owned and must not make wait block forever.
    if active_app_job; then
        owned_app_child || return 1
        kill -TERM "$app_pid" 2>/dev/null || true
        for attempt in 1 2 3; do
            active_app_job || break
            sleep 1
        done
        if active_app_job; then
            owned_app_child || return 1
            kill -KILL "$app_pid" 2>/dev/null || true
            for attempt in 1 2; do
                active_app_job || break
                sleep 1
            done
        fi
    fi
    # Do not let an uncertain or unresponsive child make cleanup unbounded.
    if active_app_job; then return 1; fi
    # A terminated timeout child is deliberately reaped; its exit is not the
    # original witness result.
    local rc
    if wait "$app_pid" 2>/dev/null; then rc=0; else rc=$?; fi
    record_status cleanup-app-child "$rc" "$rc" 0 0 || return 1
    app_pid=''
}

collect_vendor_logs() {
    local candidate count=0 rel temp="$out/.vendor-tail.tmp"
    : > "$out/vendor-log-tails.txt" || return 1
    # Only disposable directories, known vendor log names, no symlink traversal,
    # no private profiles or credentials, at most twelve 8 KiB excerpts.
    while IFS= read -r -d '' candidate; do
        (( count < 12 )) || break
        rel="${candidate#"$work"/}"
        case "$rel" in
            */.ssh/*|*/.gnupg/*|*/keys/*|*key*|*password*|*credential*|*token*|*secret*) continue ;;
        esac
        if safe_log "$candidate" "$temp" 8192 tail; then
            printf '\n[%q]\n' "$rel" >> "$out/vendor-log-tails.txt" || return 1
            cat "$temp" >> "$out/vendor-log-tails.txt" || return 1
            count=$((count + 1))
        fi
    done < <(find "$work/extracted" "$work/home" "$work/config" "$work/cache" -type f \
        \( -iname '*adt*.log' -o -iname '*aurora*.log' -o -iname '*emulator*.log' -o -iname '*qemu*.log' -o -path '*/logs/*.log' \) \
        -print0 2>/dev/null)
    python3 -c 'from pathlib import Path; import sys; Path(sys.argv[1]).unlink(missing_ok=True)' "$temp"
}

remove_work() {
    # The caller created this directory with mktemp and canonicalized it.
    [[ "$work" == /*/aurora-x64-guest.* && ! -L "$work" && "$out" != "$work" && "$out" != "$work/"* ]] || return 70
    local attempt rc=1 raw="$out/.cleanup-rm.raw"
    for attempt in 1 2 3; do
        if timeout -k 2 8 rm -rf -- "$work" > "$raw" 2>&1; then rc=0; else rc=$?; fi
        safe_log "$raw" "$out/cleanup-rm-$attempt.log" 8192 head || true
        record_status "cleanup-rm-$attempt" "$rc" "$rc" 0 "$(wc -c < "$raw")" || true
        if (( rc == 0 )) && [[ ! -e "$work" ]]; then break; fi
        (( rc != 0 )) || rc=1
        sleep 1
    done
    python3 -c 'from pathlib import Path; import sys; Path(sys.argv[1]).unlink(missing_ok=True)' "$raw" || true
    return "$rc"
}

cleanup_app_stop() {
    run_capture cleanup-app-stop 20 16384 "$adt" device app -d "$name" stop "$id"
}

finish_witness() {
    local primary_rc="$1" primary_phase="$phase" cleanup_rc=0 effective
    trap - EXIT
    set +e
    # Keep the original result visible before any cleanup can fail.
    printf 'phase=%s\nexit=%s\n' "$primary_phase" "$primary_rc" > "$out/primary-result.txt"
    if [[ -n "$adt" && "$started" == 1 ]]; then
        if [[ -n "$id" ]]; then
            cleanup_app_stop || cleanup_rc=1
        fi
        run_capture cleanup-emulator-stop 45 16384 "$adt" emulator stop -d "$name" || cleanup_rc=1
        # A failed stop never masks a primary failure. Still reap all owned
        # resources, and do not silently turn a failed cleanup into green.
    fi
    reap_app_child || cleanup_rc=1
    reap_vendor || cleanup_rc=1
    # Detached vendor processes may have written to their inherited stdout/stderr
    # after ADT returned; capture bounded diagnostic tails once they are reaped.
    local step stream
    for step in emulator-start application; do
        for stream in stdout stderr; do
            if [[ -f "$work/capture/$step.$stream" ]]; then
                safe_log "$work/capture/$step.$stream" "$out/$step-final.$stream" 16384 tail || cleanup_rc=1
            fi
        done
    done
    collect_vendor_logs || cleanup_rc=1
    cd "$out" || cleanup_rc=1
    remove_work || cleanup_rc=1
    effective="$primary_rc"
    if (( effective == 0 && cleanup_rc != 0 )); then effective="$cleanup_rc"; fi
    printf 'primary_phase=%s\nprimary_exit=%s\ncleanup_exit=%s\nfinal_exit=%s\n' \
        "$primary_phase" "$primary_rc" "$cleanup_rc" "$effective" > "$out/final-status.txt" || {
            (( effective != 0 )) || effective=1
        }
    exit "$effective"
}
