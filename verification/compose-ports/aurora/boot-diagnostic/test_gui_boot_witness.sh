#!/usr/bin/env bash
# Production shell-function controls; never launch a real emulator on the Mac.
set -euo pipefail
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$here/gui_boot_witness.sh"
base=$(mktemp -d)
trap 'rm -rf -- "$base"' EXIT
export PYTHONDONTWRITEBYTECODE=1

# Fake only environmental effects and invoke the production cycle and stop
# clauses. The private boot comparison invokes the actual Python CLI.
case_dir() {
    work="$base/$1"; out="$work/out"
    mkdir -p "$out" "$work/capture"
    trace="$work/trace"
    : > "$trace"
    started=1; adt=/owned/adt; name=owned-test; phase=test
}
run_capture() {
    case "$1" in
        gui-normal-stop) [[ "$*" == "gui-normal-stop 45 16384 $adt emulator stop -d $name" ]] || return 1; printf 'stop\n' >> "$trace"; [[ "${stop_fail:-0}" == 0 ]];;
        gui-normal-start) [[ "$*" == "gui-normal-start 60 65536 $adt emulator start -d $name --ssh-port 2223" ]] || return 1; printf 'start\n' >> "$trace";;
        *) return 1;;
    esac
}
gui_owned_forwarder() { [[ "${wrong_owner:-0}" == 0 ]]; }
owned_vendor_pids() { if [[ "${lingering_child:-0}" == 1 ]]; then printf '123\n'; fi; }
timeout() {
    [[ "$*" == "-k 2 4 ss -H -ltn sport = :2223" ]] || return 1
    if [[ "${lingering_port:-0}" == 1 ]]; then printf 'listener\n'; fi
}
sleep() { SECONDS=$((SECONDS + 45)); }
gui_observe_boot() {
    printf '%s\n' "$1" >> "$trace"
    if [[ "${first_fail:-0}" == 1 && "$1" == first-boot ]]; then return 1; fi
    case "$1" in
        first-boot) printf '20d76d09-efb5-4589-b7f0-dba1677ba45d' > "$work/capture/$1.boot-id";;
        second-boot)
            if [[ "${same_boot:-0}" == 1 ]]; then
                cp "$work/capture/first-boot.boot-id" "$work/capture/$1.boot-id"
            else printf '30d76d09-efb5-4589-b7f0-dba1677ba45d' > "$work/capture/$1.boot-id"; fi;;
        *) return 1;;
    esac
}
case_dir success
( gui_cycle ) >/dev/null
[[ "$(cat "$trace")" == $'first-boot\nstop\nstart\nsecond-boot' ]]
grep -Fxq 'application-execution=not-tested' "$out/gui-boot-result.txt"
grep -Fxq '{"distinct_boot_ids": true}' "$out/distinct-boot.json"
echo 'PASS: one normal stop/start and independent distinct boot proof'
for mode in first_fail wrong_owner stop_fail lingering_child lingering_port same_boot; do
    case_dir "$mode"
    if ( export "$mode=1"; gui_cycle ) >/dev/null; then
        echo "unexpected accepted $mode" >&2; exit 1
    fi
    [[ ! -e "$out/gui-boot-result.txt" ]]
    if [[ "$mode" != same_boot ]] && grep -Fxq start "$trace"; then exit 1; fi
    echo "PASS: $mode cannot establish comparison or unauthorized restart"
done

# Exact production frame capture with fake fresh/failed host capture tools.
# Old frame and OCR must not satisfy the new observation.
case_dir capture
qemu=/owned/qemu
frame_mode=normal
timeout() {
    case "$3" in
        8) [[ "$4 $5 $6" == 'import -window root' ]] || return 1
           [[ "$frame_mode" != failed ]] || return 1
           printf 'fixturepixels' > "$7";;
        5) [[ "$4" == identify ]] || return 1
           printf '1280x1800';;
        12) [[ "$4" == tesseract ]] || return 1
            printf 'Settings\nCamera\nPhone\nprivate OCR\n';;
        *) return 1;;
    esac
}
gui_capture_frame frame >/dev/null
grep -Fxq '{"screen": "launcher-labels-observed"}' "$out/frame.json"
[[ ! -e "$out/frame.png" && ! -e "$out/frame-ocr.raw" ]] || exit 1
frame_mode=failed
gui_capture_frame frame >/dev/null
grep -Fxq '{"screen":"ocr-or-capture-unavailable"}' "$out/frame.json"
[[ ! -e "$work/frame.png" && ! -e "$work/capture/frame-ocr.raw" ]] || exit 1
if grep -R -Fq 'private OCR' "$out"; then exit 1; fi
echo 'PASS: fresh frame only; failed capture cannot reuse stale pixels/OCR or export them'
