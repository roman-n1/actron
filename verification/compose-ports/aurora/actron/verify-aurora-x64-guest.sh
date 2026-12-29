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
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/aurora-x64-guest.XXXXXXXX")
export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
# Xvfb provides the virtual display; Mesa software GL does not disable CPU KVM.
export GDK_BACKEND=x11 LIBGL_ALWAYS_SOFTWARE=1
mkdir -p "$HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$work/extracted"
name=emulator-5.2.1.200
adt=''
started=0
app_pid=''
cleanup() {
    status=$?
    trap - EXIT
    if [[ -n "$adt" && "$started" == 1 ]]; then
        timeout 20 "$adt" device app -d "$name" stop "$id" >/dev/null 2>&1 || true
        timeout 45 "$adt" emulator stop -d "$name" >/dev/null 2>&1 || true
    fi
    if [[ -n "$app_pid" ]]; then
        kill "$app_pid" 2>/dev/null || true
        wait "$app_pid" 2>/dev/null || true
    fi
    rm -rf -- "$work"
    exit "$status"
}
trap cleanup EXIT

sha256sum "$archive" "${rpms[0]}" "$bridge" > "$out/input-sha256.txt"
cp "$packages/provenance.txt" "$out/rpm-provenance.txt"
7z x -y "-o$work/extracted" "$archive" >/dev/null
# Exact inspected offline distribution layout. Its unchanged installer writes
# config.toml and registers emulator-5.2.1.200 itself. No additional add or alias.
vendor="$work/extracted"
adt="$vendor/bin/adt"
test -x "$adt"
qemu="$vendor/tools/qemu/bin/qemu-system-x86_64"
test -x "$qemu"
# Actual runner linker/runtime check before launching any guest.
ldd "$adt" "$qemu" > "$out/vendor-runtime-deps.txt"
if grep -Fq "not found" "$out/vendor-runtime-deps.txt"; then
    cat "$out/vendor-runtime-deps.txt" >&2
    exit 1
fi
timeout 20 "$qemu" --version > "$out/vendor-qemu-version.txt"
timeout 20 "$adt" --version > "$out/vendor-adt-version.txt"
test -s "$vendor/emulators/5.2.1.200/Aurora_OS-5.2.1.200-Emulator_x86_64.qcow2"
test -f "$vendor/install.sh"
(cd "$vendor" && timeout 90 bash ./install.sh < /dev/null) >"$out/installer.log" 2>&1
test -s "$vendor/config.toml"
grep -Fxq "Installed emulator: $name" "$out/installer.log"
cd "$vendor"
timeout 30 "$adt" device list --emulators-only > "$out/emulator-list.txt"
grep -Fq "$name" "$out/emulator-list.txt"
timeout 30 "$adt" emulator config -d "$name" set acceleration on
timeout 30 "$adt" emulator config -d "$name" set cpus 2
timeout 30 "$adt" emulator config -d "$name" set memory 2048
timeout 30 "$adt" emulator config -d "$name" set downscale 1
# GUI lives exclusively inside this job's Xvfb; no remote display or public listener.
started=1
timeout 60 "$adt" emulator start -d "$name" > "$out/emulator-start.log" 2>&1

# Wait for the new guest to respond, then independently identify OS and architecture.
boot_deadline=$((SECONDS + 240))
while ! timeout 8 "$adt" device exec -d "$name" -- uname -m > "$out/guest-arch.txt" 2>/dev/null; do
    if (( SECONDS >= boot_deadline )); then echo 'Guest did not boot in the bounded window.' >&2; exit 1; fi
    sleep 3
done
grep -Fxq 'x86_64' "$out/guest-arch.txt"
timeout 20 "$adt" device exec -d "$name" -- cat /etc/os-release > "$out/guest-os-release.txt"
grep -Eiq '^(NAME|PRETTY_NAME|ID)="?[^\"]*aurora' "$out/guest-os-release.txt"
grep -Eq '^(VERSION|VERSION_ID|PRETTY_NAME)=.*5\.2\.1([.]|[^[:alnum:]]|$)' "$out/guest-os-release.txt"

timeout 120 "$adt" device deploy -d "$name" --silent -- "${rpms[0]}" > "$out/deploy.log" 2>&1
timeout 30 "$adt" device exec -d "$name" -- rpm -q --qf '%{NAME}-%{VERSION}-%{RELEASE}.%{ARCH}.rpm' "$id" > "$out/installed-rpm.txt"
grep -Fxq "$(basename -- "${rpms[0]}")" "$out/installed-rpm.txt"
timeout 30 "$adt" device exec -d "$name" -- sha256sum "/usr/share/$id/lib/libactron_aurora_bridge.so" > "$out/installed-bridge-sha256.txt"
grep -Eq "^${expected_bridge}[[:space:]]" "$out/installed-bridge-sha256.txt"
# This command runs the application inside the actual guest with its normal sandbox.
timeout 240 "$adt" device app -d "$name" start "$id" > "$out/application.log" 2>&1 &
app_pid=$!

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
coords=$(wait_for_frame 0)
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
coords=$(wait_for_frame 1)
read -r x y <<< "$coords"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
(( x < 1280 && y < 1800 ))
timeout 15 xdotool mousemove --sync "$x" "$y" click 1
wait_for_frame 2 >/dev/null
printf 'Actual Aurora 5.2.1 x86_64 guest rendered 0→1→2 complete runs from signed RPM and exact Actron bridge.\n' | tee "$out/result.txt"
