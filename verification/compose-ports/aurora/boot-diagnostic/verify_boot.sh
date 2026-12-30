#!/usr/bin/env bash
# Boot-only experiment. No RPM, no guest application, no authentication bypass.
set -euo pipefail
diagnostic_mode="${ACTRON_DIAGNOSTIC_MODE:-boot}"
[[ "$diagnostic_mode" == boot || "$diagnostic_mode" == adt-connect || "$diagnostic_mode" == adt-stdin || "$diagnostic_mode" == gui-boot ]]
archive="${1:?absolute official archive path}"
out="${2:?absolute new evidence path}"
[[ "$archive" == /* && "$out" == /* ]]
test "$(uname -m)" = x86_64
test -r /dev/kvm && test -w /dev/kvm
test "$(ip -o link show | cut -d: -f2 | tr -d ' ')" = lo
test -n "${DISPLAY:-}"
test "$(md5sum "$archive" | cut -d' ' -f1)" = 33c55d3d40488b246f9ac07a184548ad
test "$(sha256sum "$archive" | cut -d' ' -f1)" = ae5c91fbe5f4ae3666e18e447c206183580b0b5501e844b1a75191e1a6b39c14
mkdir -p "$out"
test -z "$(find "$out" -mindepth 1 -maxdepth 1 -print -quit)"
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$here/../actron/aurora-guest-witness-support.sh"
if [[ "$diagnostic_mode" == gui-boot ]]; then
    # GUI diagnostic exports finite labels only; shared cleanup still owns
    # the process and records the primary/cleanup result independently.
    safe_log() { : > "$2"; }
    collect_vendor_logs() { :; }
fi
work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/aurora-x64-guest.XXXXXXXX")
work=$(cd "$work" && pwd -P)
export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
export GDK_BACKEND=x11 LIBGL_ALWAYS_SOFTWARE=1
name=emulator-5.2.1.200
# Empty id explicitly prevents the shared cleanup from invoking app commands.
id=''
adt=''
started=0
app_pid=''
phase=setup
trap 'finish_witness "$?"' EXIT
printf 'phase\tcommand_exit\tresult_exit\tstdout_bytes\tstderr_bytes\n' > "$out/phase-status.tsv"
mkdir -p "$HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$work/extracted" "$work/capture"
phase=extract
7z x -y "-o$work/extracted" "$archive" >/dev/null
vendor="$work/extracted"
adt="$vendor/bin/adt"
qemu="$vendor/tools/qemu/bin/qemu-system-x86_64"
test -x "$adt" && test -x "$qemu"
test -s "$vendor/emulators/5.2.1.200/Aurora_OS-5.2.1.200-Emulator_x86_64.qcow2"
phase=vendor-runtime
run_capture vendor-qemu-version 20 16384 "$qemu" --version
run_capture vendor-adt-version 20 16384 "$adt" --version
phase=installer
cd "$vendor"
run_capture installer 90 65536 bash ./install.sh < /dev/null
test -s "$vendor/config.toml"
grep -Fxq "Installed emulator: $name" "$work/capture/installer.stdout" "$work/capture/installer.stderr"
phase=emulator-list
run_capture emulator-list 30 16384 "$adt" device list --emulators-only
grep -Fq "$name" "$work/capture/emulator-list.stdout"
phase=emulator-configuration
run_capture config-accel 30 16384 "$adt" emulator config -d "$name" set acceleration on
run_capture config-cpus 30 16384 "$adt" emulator config -d "$name" set cpus 2
run_capture config-memory 30 16384 "$adt" emulator config -d "$name" set memory 2048
run_capture config-downscale 30 16384 "$adt" emulator config -d "$name" set downscale 1
# The port is explicitly pinned within the isolated namespace, no real device.
run_capture config-port 30 16384 "$adt" emulator config -d "$name" set ssh_port 2223
run_capture config-port-get 30 16384 "$adt" emulator config -d "$name" get ssh_port
phase=emulator-start
started=1
run_capture emulator-start 60 65536 "$adt" emulator start -d "$name" --ssh-port 2223
if [[ "$diagnostic_mode" == gui-boot ]]; then
    source "$here/gui_boot_witness.sh"
    gui_cycle
    exit $?
fi

capture_display() {
    local label="$1" raw="$work/boot-$1.png"
    local dimensions="$work/capture/$label-display-size.raw" ocr="$work/capture/$label-display-ocr.raw"
    # Raw pixels, OCR and even stderr remain in disposable private work.
    # Only canonical dimensions and a fixed display-classification enum leave it.
    if timeout -k 2 8 import -window root "$raw" > "$work/capture/$label-display-import.stdout" 2> "$work/capture/$label-display-import.stderr" && test -s "$raw" && (( $(wc -c < "$raw") <= 8388608 )); then
        if ! timeout -k 2 5 identify -format '%wx%h\n' "$raw" > "$dimensions" 2> "$work/capture/$label-display-size.stderr"; then
            : > "$dimensions"
        fi
        if timeout -k 2 12 tesseract "$raw" stdout -l eng --psm 11 > "$ocr" 2> "$work/capture/$label-display-ocr.stderr"; then
            python3 "$here/boot_probe.py" display "$dimensions" "$ocr" > "$out/$label-display.txt"
        else
            # Preserve the partial raw OCR privately, publish only fixed failure.
            printf 'dimensions=unavailable\nclassification=ocr-unavailable\n' > "$out/$label-display.txt"
        fi
    else
        printf 'dimensions=unavailable\nclassification=capture-unavailable\n' > "$out/$label-display.txt"
    fi
}

trace_adt_connect() {
    # Compare one untraced and one traced invocation of the same official
    # registered-device command. Only trace our child, never attach to a PID.
    local raw="$work/capture/adt-connect" baseline_rc=0 trace_rc=0
    : > "$raw.trace" || return 70
    timeout -k 2 12 "$adt" device exec -d "$name" -- uname -m < /dev/null > "$raw.baseline.stdout" 2> "$raw.baseline.stderr" || baseline_rc=$?
    python3 "$here/connect_trace.py" "$raw.trace" "$raw.baseline.stderr" "$raw.baseline.stdout" "$baseline_rc" --baseline > "$out/adt-connect-baseline.json" || return 70
    if ! command -v strace >/dev/null; then
        python3 "$here/connect_trace.py" "$raw.trace" "$raw.baseline.stderr" "$raw.baseline.stdout" 127 --unavailable > "$out/adt-connect-report.json" || return 70
        return 1
    fi
    # Only connect addresses/status are traced; no read/write/send buffers,
    # environment, key traversal, host trust overrides, or direct SSH.
    timeout -k 2 15 strace -f -qq -e trace=connect -o "$raw.trace" "$adt" device exec -d "$name" -- uname -m < /dev/null > "$raw.stdout" 2> "$raw.stderr" || trace_rc=$?
    python3 "$here/connect_trace.py" "$raw.trace" "$raw.stderr" "$raw.stdout" "$trace_rc" > "$out/adt-connect-report.json" || return 70
    # Denied/partial trace is not proof of no connection. No retry or bypass.
    python3 -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1]))["capture"] == "complete" else 1)' "$out/adt-connect-report.json"
}

# Vendor status is diagnostic only; not a guest readiness oracle.
phase=boot-probe
capture_display initial
run_capture device-status-initial 8 4096 "$adt" device status -d "$name" || true
run_capture resolver 5 4096 getent ahosts localhost || true
printf 'attempt\towned_qemu_alive\towned_qemu_listener\tipv4\tipv6\tordinary\tforced_tty\n' > "$out/boot-classification.tsv"
deadline=$((SECONDS + 240))
attempt=0
classification=not-run
while (( SECONDS < deadline )); do
    attempt=$((attempt + 1))
    printf -v label 'boot-%03d' "$attempt"
    # Bound private host socket data; only write boolean ownership and fixed
    # protocol classifications to public evidence, never PID command lines.
    if timeout -k 2 4 ss -H -ltnp 'sport = :2223' > "$work/capture/$label-ss" 2>/dev/null; then
        owned=$(python3 "$here/boot_probe.py" owned "$work/capture/$label-ss" "$work" "$qemu")
    else
        owned=no
    fi
    qemu_alive=no
    while IFS= read -r pid; do
        [[ -n "$pid" ]] || continue
        if exe=$(owned_vendor_executable "$pid") && [[ "$exe" == extracted/tools/qemu/bin/qemu-system-x86_64 ]]; then
            qemu_alive=yes
            break
        fi
    done <<< "$(owned_vendor_pids)"
    ipv4=not-probed
    ipv6=not-probed
    if [[ "$owned" == yes ]]; then
        ipv4=$(python3 "$here/boot_probe.py" probe 127.0.0.1)
        ipv6=$(python3 "$here/boot_probe.py" probe ::1)
    fi
    ordinary=not-probed
    forced_tty=not-probed
    # Compare both documented ADT modes only after independent SSH readiness.
    if [[ "$ipv4" == ssh-banner || "$ipv6" == ssh-banner ]]; then
        if [[ "$diagnostic_mode" == adt-stdin ]]; then
            # This experiment is valid only on the owned IPv4 forwarder from
            # the previous real trace. No input bytes or trust changes.
            if [[ "$ipv4" != ssh-banner || "$owned" != yes || "$qemu_alive" != yes ]]; then
                sleep 3
                continue
            fi
            printf "%s\t%s\t%s\t%s\t%s\t%s\t%s\n" "$attempt" "$qemu_alive" "$owned" "$ipv4" "$ipv6" stdin-only not-probed >> "$out/boot-classification.tsv"
            phase=adt-stdin-diagnosis
            printf "boot=unverified\napp_execution=not-tested\n" > "$out/boot-result.txt"
            # The probe emits only finite classifications; tee the same report
            # into the job log so a browser download is never required.
            python3 "$here/stdin_probe.py" "$adt" "$name" | tee "$out/adt-stdin-report.json"
            if python3 -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1]))["identity_classification"] == "guest-boot-verified" else 1)' "$out/adt-stdin-report.json"; then
                printf "boot=verified\napp_execution=not-tested\n" > "$out/boot-result.txt"
            fi
            capture_display final
            exit 0
        fi
        if [[ "$diagnostic_mode" == adt-connect ]]; then
            # Report witness precondition before the distinct, bounded trace.
            printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$attempt" "$qemu_alive" "$owned" "$ipv4" "$ipv6" 'trace-only' 'not-probed' >> "$out/boot-classification.tsv"
            phase=adt-connect-diagnosis
            printf 'boot=unverified\napp_execution=not-tested\n' > "$out/boot-result.txt"
            trace_rc=0
            trace_adt_connect || trace_rc=$?
            capture_display final
            exit "$trace_rc"
        fi
        run_capture "$label-device-status" 8 4096 "$adt" device status -d "$name" || true
        for mode in ordinary forced-tty; do
            args=(-d "$name")
            [[ "$mode" == ordinary ]] || args+=(-t)
            arch_rc=0 os_rc=0 sentinel_rc=0
            run_capture "$label-$mode-arch" 8 16384 "$adt" device exec "${args[@]}" -- uname -m < /dev/null || arch_rc=$?
            run_capture "$label-$mode-os" 8 16384 "$adt" device exec "${args[@]}" -- cat /etc/os-release < /dev/null || os_rc=$?
            run_capture "$label-$mode-sentinel" 8 16384 "$adt" device exec "${args[@]}" -- sh -c 'printf "ACTRON_BOOT_DIAGNOSTIC\\n"; exit 23' < /dev/null || sentinel_rc=$?
            tty=()
            [[ "$mode" == ordinary ]] || tty+=(--tty)
            result=$(python3 "$here/boot_probe.py" classify "$owned" "$ipv4" "$ipv6" \
                "$work/capture/$label-$mode-arch.stdout" "$work/capture/$label-$mode-os.stdout" \
                "$work/capture/$label-$mode-sentinel.stdout" "$sentinel_rc" "$arch_rc" "$os_rc" "${tty[@]}")
            if [[ "$mode" == ordinary ]]; then ordinary="$result"; else forced_tty="$result"; fi
        done
    elif [[ "$owned" == no ]]; then
        ordinary=no-owned-forwarder
    elif [[ "$ipv4" == tcp-no-ssh || "$ipv6" == tcp-no-ssh ]]; then
        ordinary=forwarder-without-ssh
    else
        ordinary=forwarder-unreachable
    fi
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$attempt" "$qemu_alive" "$owned" "$ipv4" "$ipv6" "$ordinary" "$forced_tty" >> "$out/boot-classification.tsv"
    classification="$ordinary/$forced_tty"
    if [[ "$ordinary" == guest-boot-verified || "$forced_tty" == guest-boot-verified ]]; then
        (( SECONDS < deadline )) || break
        printf 'boot=verified\nordinary=%s\nforced_tty=%s\napp_execution=not-tested\n' "$ordinary" "$forced_tty" > "$out/boot-result.txt"
        capture_display final
        phase=boot-verified
        exit 0
    fi
    sleep 3
done
capture_display final
run_capture device-status-final 8 4096 "$adt" device status -d "$name" || true
printf 'boot=unverified\nlast_classification=%s\napp_execution=not-tested\n' "$classification" > "$out/boot-result.txt"
exit 124
