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
id=io.github.romann1.ActronComposeSmoke
mapfile -t rpms < <(find "$packages" -maxdepth 1 -type f -name "$id-*.x86_64.rpm" ! -name '*debuginfo*' ! -name '*debugsource*')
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
ldd "$adt" "$qemu" > "$out/vendor-runtime-deps.txt"
if grep -Fq "not found" "$out/vendor-runtime-deps.txt"; then
    cat "$out/vendor-runtime-deps.txt" >&2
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
run_capture emulator-start 60 65536 "$adt" emulator start -d "$name"
cat "$out/emulator-start.stdout" "$out/emulator-start.stderr" > "$out/emulator-start.log"

# Require actual exact, nonempty architecture data, not merely ADT's exit code.
phase=guest-arch
wait_for_guest_arch 240 3
phase=guest-os-release
run_capture guest-os-release 20 16384 "$adt" device exec -d "$name" -- cat /etc/os-release
cp "$out/guest-os-release.stdout" "$out/guest-os-release.txt"
grep -Eiq '^(NAME|PRETTY_NAME|ID)="?[^\"]*aurora' "$work/capture/guest-os-release.stdout"
grep -Eq '^(VERSION|VERSION_ID|PRETTY_NAME)=.*5\.2\.1([.]|[^[:alnum:]]|$)' "$work/capture/guest-os-release.stdout"

phase=deploy
run_capture deploy 120 65536 "$adt" device deploy -d "$name" --silent -- "${rpms[0]}"
cat "$out/deploy.stdout" "$out/deploy.stderr" > "$out/deploy.log"
phase=installed-rpm
run_capture installed-rpm 30 16384 "$adt" device exec -d "$name" -- rpm -q --qf '%{NAME}-%{VERSION}-%{RELEASE}.%{ARCH}.rpm' "$id"
cp "$out/installed-rpm.stdout" "$out/installed-rpm.txt"
grep -Fxq "$(basename -- "${rpms[0]}")" "$work/capture/installed-rpm.stdout"
phase=installed-bridge
run_capture installed-bridge-sha256 30 16384 "$adt" device exec -d "$name" -- sha256sum "/usr/share/$id/lib/libactron_aurora_bridge.so"
cp "$out/installed-bridge-sha256.stdout" "$out/installed-bridge-sha256.txt"
grep -Eq "^${expected_bridge}[[:space:]]" "$work/capture/installed-bridge-sha256.stdout"
# This command runs the application inside the actual guest with its normal sandbox.
phase=application-start
timeout -k 2 240 "$adt" device app -d "$name" start "$id" > "$work/capture/application.stdout" 2> "$work/capture/application.stderr" &
app_pid=$!
# Spawning the timeout child is deliberately not reported as guest success.
record_status application-start pending pending 0 0

# Each successful screen is independently captured from the X server, not from logs or a test double.
# Once a frame passes, click the unique visible OCR Run label in that same frame exactly once.
wait_for_frame() {
    local count="$1" deadline=$((SECONDS + 65)) coords
    while (( SECONDS < deadline )); do
        # Never let a failed capture/OCR reuse the previous iteration's input.
        rm -f -- "$work/frame.png" "$work/frame.tsv" || return 1
        if timeout 8 import -window root "$work/frame.png" && test -s "$work/frame.png"; then
            cp "$work/frame.png" "$out/last-frame.png" || return 1
            if timeout 10 tesseract "$work/frame.png" "$work/frame" -l eng --psm 11 tsv 2> "$work/ocr.log" && test -s "$work/frame.tsv"; then
                if coords=$(python3 "$here/check_guest_screen.py" "$work/frame.tsv" "$count" 2> "$out/last-rejection.txt"); then
                    cp "$work/frame.png" "$out/runs-$count.png" || return 1
                    cp "$work/frame.tsv" "$out/runs-$count.tsv" || return 1
                    printf '%s\n' "$coords"
                    return 0
                fi
            fi
        fi
        sleep 1
    done
    if [[ -s "$work/frame.tsv" ]]; then cp "$work/frame.tsv" "$out/last-frame.tsv" || return 1; fi
    echo "Did not observe actual UI Runs: $count with required labels." >&2
    return 1
}
phase=ui-runs-0
coords=$(wait_for_frame 0)
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
phase=ui-runs-1
coords=$(wait_for_frame 1)
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
phase=ui-runs-2
wait_for_frame 2 >/dev/null
phase=complete
printf 'Actual Aurora 5.2.1 x86_64 guest rendered 0→1→2 complete runs from signed RPM and exact Actron bridge.\n' | tee "$out/result.txt"
