#!/usr/bin/env bash
# Disposable, offline-network x86_64 Linux runner only; not a host smoke or control UI.
set -euo pipefail

archive="${1:?absolute path to official Aurora 5.2.1.200 archive}"
packages="${2:?absolute directory with signed Actron RPM}"
bridge="${3:?absolute path to real built Actron bridge}"
out="${4:?absolute directory for synthetic guest witness}"
[[ "$archive" == /* && "$packages" == /* && "$bridge" == /* && "$out" == /* ]]
test "$(uname -m)" = x86_64
test -r /dev/kvm && test -w /dev/kvm
# The parent CI step must put this test in an isolated, loopback-only net namespace.
test "$(ip -o link show | cut -d: -f2 | tr -d ' ')" = lo
test -n "${DISPLAY:-}"
test "$(md5sum "$archive" | cut -d' ' -f1)" = 33c55d3d40488b246f9ac07a184548ad
test "$(sha256sum "$archive" | cut -d' ' -f1)" = ae5c91fbe5f4ae3666e18e447c206183580b0b5501e844b1a75191e1a6b39c14
fixture_id=io.github.romann1.ActronComposeSmoke
id=""
mapfile -t rpms < <(find "$packages" -maxdepth 1 -type f -name "$fixture_id-*.x86_64.rpm" ! -name '*debuginfo*' ! -name '*debugsource*')
test "${#rpms[@]}" = 1
test -s "$bridge"
grep -Fxq 'arch=x86_64' "$packages/provenance.txt"
grep -Fxq 'mode=compose-real-actron' "$packages/provenance.txt"
grep -Fxq 'actron=ec4934b83990801e4ad3c8c941f39dfb889aa7c3' "$packages/provenance.txt"
expected_bridge=$(sha256sum "$bridge" | cut -d' ' -f1)

mkdir -p "$out"
# Refuse to overwrite a previous evidence directory or accept stale artifacts.
test -z "$(find "$out" -mindepth 1 -maxdepth 1 -print -quit)"
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$here/aurora-guest-witness-support.sh"
# This witness publishes only bounded classifications, never vendor text,
# failed screens, OCR, or remote command output. The shared lifecycle still
# owns cleanup; override diagnostic export in this fixture alone.
safe_log() { : > "$2"; }
collect_vendor_logs() { :; }
remote_probe="$here/../boot-diagnostic/guest_commands.py"
# Shared cleanup invokes this hook while retaining its normal owned-child,
# pidfd, primary-result and directory-cleanup checks.
cleanup_app_stop() {
    run_capture cleanup-app-stop 25 16384 python3 "$remote_probe" "$adt" "$name" stop
}
work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/aurora-x64-guest.XXXXXXXX")
work=$(cd "$work" && pwd -P)
export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
# Xvfb provides the virtual display; Mesa software GL does not disable CPU KVM.
export GDK_BACKEND=x11 LIBGL_ALWAYS_SOFTWARE=1
name=emulator-5.2.1.200
adt=''
started=0
app_pid=''
phase=setup
trap 'finish_witness "$?"' EXIT
printf 'phase\tcommand_exit\tresult_exit\tstdout_bytes\tstderr_bytes\n' > "$out/phase-status.tsv"
mkdir -p "$HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$work/extracted" "$work/capture"

sha256sum "$archive" "${rpms[0]}" "$bridge" > "$out/input-sha256.txt"
cp "$packages/provenance.txt" "$out/rpm-provenance.txt"
phase=extract
7z x -y "-o$work/extracted" "$archive" >/dev/null
# Exact inspected offline distribution layout. Its unchanged installer writes
# config.toml and registers emulator-5.2.1.200 itself. No additional add or alias.
vendor="$work/extracted"
adt="$vendor/bin/adt"
test -x "$adt"
qemu="$vendor/tools/qemu/bin/qemu-system-x86_64"
test -x "$qemu"
phase=vendor-runtime
# Actual runner linker/runtime check before launching any guest.
ldd "$adt" "$qemu" > "$work/capture/vendor-runtime-deps.txt"
if grep -Fq "not found" "$work/capture/vendor-runtime-deps.txt"; then
    echo "vendor-runtime-missing" >&2
    exit 1
fi
# Publish only the already sanitized diagnostic excerpt; identity gates use
# the original capture inside the disposable work directory.
run_capture vendor-qemu-version 20 16384 "$qemu" --version
cp "$out/vendor-qemu-version.stdout" "$out/vendor-qemu-version.txt"
run_capture vendor-adt-version 20 16384 "$adt" --version
cp "$out/vendor-adt-version.stdout" "$out/vendor-adt-version.txt"
test -s "$vendor/emulators/5.2.1.200/Aurora_OS-5.2.1.200-Emulator_x86_64.qcow2"
test -f "$vendor/install.sh"
phase=installer
cd "$vendor"
run_capture installer 90 65536 bash ./install.sh < /dev/null
cat "$out/installer.stdout" "$out/installer.stderr" > "$out/installer.log"
test -s "$vendor/config.toml"
grep -Fxq "Installed emulator: $name" "$work/capture/installer.stdout" "$work/capture/installer.stderr"
phase=emulator-list
run_capture emulator-list 30 16384 "$adt" device list --emulators-only
cp "$out/emulator-list.stdout" "$out/emulator-list.txt"
grep -Fq "$name" "$work/capture/emulator-list.stdout"
phase=emulator-config
run_capture emulator-config-acceleration 30 16384 "$adt" emulator config -d "$name" set acceleration on
run_capture emulator-config-cpus 30 16384 "$adt" emulator config -d "$name" set cpus 2
run_capture emulator-config-memory 30 16384 "$adt" emulator config -d "$name" set memory 2048
run_capture emulator-config-downscale 30 16384 "$adt" emulator config -d "$name" set downscale 1
# GUI lives exclusively inside this job's Xvfb; no remote display or public listener.
phase=emulator-start
started=1
run_capture config-port 30 16384 "$adt" emulator config -d "$name" set ssh_port 2223
run_capture emulator-start 60 65536 "$adt" emulator start -d "$name" --ssh-port 2223
cat "$out/emulator-start.stdout" "$out/emulator-start.stderr" > "$out/emulator-start.log"

# Require the exact owned IPv4 forwarder and a real SSH banner. Never
# infer identity from a successful empty ADT call.
phase=guest-forwarder
boot_probe="$here/../boot-diagnostic/boot_probe.py"
deadline=$((SECONDS + 240))
ready=0
while (( SECONDS < deadline )); do
    if timeout -k 2 4 ss -H -ltnp 'sport = :2223' > "$work/capture/ss.txt" 2>/dev/null &&
       [[ "$(python3 "$boot_probe" owned "$work/capture/ss.txt" "$work" "$qemu")" == yes ]] &&
       [[ "$(python3 "$boot_probe" probe 127.0.0.1)" == ssh-banner ]]; then
        ready=1
        break
    fi
    sleep 3
done
[[ "$ready" == 1 ]]
printf 'owned-ipv4-ssh-banner=verified\n' | tee "$out/forwarder.txt"
phase=guest-identity
python3 "$remote_probe" "$adt" "$name" identity | tee "$out/identity.json"

# Explicit absent RPM plus a positive rpm query control is mandatory
# on this fresh guest. This is diagnostic only, never restart services.
phase=deployment-baseline
python3 "$remote_probe" "$adt" "$name" preflight "$(basename -- "${rpms[0]}")" | tee "$out/deployment-baseline.json"

phase=deploy
python3 "$remote_probe" "$adt" "$name" deploy "${rpms[0]}" | tee "$out/deploy.json"
phase=installed-rpm
python3 "$remote_probe" "$adt" "$name" rpm "$(basename -- "${rpms[0]}")" | tee "$out/installed-rpm.json"
phase=installed-bridge
python3 "$remote_probe" "$adt" "$name" bridge "$expected_bridge" | tee "$out/installed-bridge.json"
phase=application-start
id="$fixture_id"
python3 "$remote_probe" "$adt" "$name" start > "$work/capture/application.stdout" 2> "$work/capture/application.stderr" &
app_pid=$!
record_status application-start pending pending 0 0

# A completed, unsuccessful ADT start is not a valid witness. An active
# start may legitimately own a foreground app; the real UI is the proof.
check_app_start() {
    [[ -n "$app_pid" ]] || return 0
    if active_app_job; then
        owned_app_child
        return
    fi
    local status=0
    wait "$app_pid" || status=$?
    app_pid=''
    record_status application-start "$status" "$status" 0 0
    (( status == 0 ))
}

# Each successful screen is independently captured from the X server, not from logs or a test double.
# Once a frame passes, click the unique visible OCR Run label in that same frame exactly once.
wait_for_frame() {
    local count="$1" deadline=$((SECONDS + 65)) coords
    while (( SECONDS < deadline )); do
        # Never let a failed capture/OCR reuse the previous iteration's input.
        rm -f -- "$work/frame.png" "$work/frame.tsv" || return 1
        if timeout 8 import -window root "$work/frame.png" && test -s "$work/frame.png"; then
            if timeout 10 tesseract "$work/frame.png" "$work/frame" -l eng --psm 11 tsv 2> "$work/ocr.log" && test -s "$work/frame.tsv"; then
                if coords=$(python3 "$here/check_guest_screen.py" "$work/frame.tsv" "$count" 2> "$work/last-rejection.txt"); then
                    # No pixels or OCR text cross the diagnostic boundary.
                    printf "real-frame-runs=%s\n" "$count" > "$out/runs-$count.txt" || return 1
                    printf "real-frame-runs=%s\n" "$count" >&2
                    printf '%s\n' "$coords"
                    return 0
                fi
            fi
        fi
        sleep 1
    done
    echo "Did not observe actual UI Runs: $count with required labels." >&2
    return 1
}
phase=ui-runs-0
coords=$(wait_for_frame 0)
check_app_start
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
printf "real-click=1\n" | tee "$out/click-1.txt"
phase=ui-runs-1
coords=$(wait_for_frame 1)
check_app_start
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
printf "real-click=2\n" | tee "$out/click-2.txt"
phase=ui-runs-2
wait_for_frame 2 >/dev/null
check_app_start
phase=complete
printf 'Actual Aurora 5.2.1 x86_64 guest rendered 0→1→2 complete runs from signed RPM and exact Actron bridge.\n' | tee "$out/result.txt"
