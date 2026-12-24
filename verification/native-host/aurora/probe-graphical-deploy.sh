#!/usr/bin/env bash
# Disposable official emulator, standard signed package deployment only.
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "usage: $0 SIGNED_X86_64_RPM NEW_WORK_DIRECTORY" >&2
    exit 2
fi
rpm=$(realpath -- "$1")
work=$(realpath -m -- "$2")
test -f "$rpm"
test "$(uname -m)" = x86_64
mkdir -- "$work"
mkdir -p "$work/dist" "$work/evidence"
evidence="$work/evidence"
sha256sum "$rpm" >"$evidence/rpm-sha256.txt"
archive=standalone-emulator-5.2.1.200-linux-x86_64.7z
curl -fL --connect-timeout 15 --max-time 480 --retry 1 \
    -o "$work/$archive" "https://sdk-repo.omprussia.ru/sdk/installers/5.2.1/5.2.1.200-release/AuroraEmulator/$archive"
printf '%s  %s\n' ae5c91fbe5f4ae3666e18e447c206183580b0b5501e844b1a75191e1a6b39c14 "$work/$archive" | sha256sum -c
7z x -bd -bb0 -o"$work/dist" "$work/$archive" >/dev/null
export HOME="$work/home"
export XDG_CONFIG_HOME="$HOME/.config" XDG_DATA_HOME="$HOME/.local/share" XDG_CACHE_HOME="$HOME/.cache"
mkdir -p "$HOME" "$XDG_CONFIG_HOME" "$XDG_DATA_HOME" "$XDG_CACHE_HOME"
cd "$work/dist"
timeout 45 bash ./install.sh
test -s config.toml
adt="$PWD/bin/adt"
qemu="$PWD/tools/qemu/bin/qemu-system-x86_64"
guest="$PWD/emulators/5.2.1.200/DefaultEmulator"
key="$PWD/ssh/id_rsa"
test -f "$guest/image.qcow2"
test -d "$guest/vmshare"
test -d "$guest/ssh"
test -f "$key"
export LIBGL_ALWAYS_SOFTWARE=1
glxinfo -B >"$evidence/host-glx.txt"
# GLX through a local Xvfb, unlike the already-proven TCG VNC boot probe.
# No display/socket on the network; only the disposable guest's SSH is forwarded.
if [[ -r /dev/kvm && -w /dev/kvm ]]; then
    acceleration=(-cpu host -accel kvm)
else
    acceleration=(-cpu max -accel tcg,thread=multi)
fi
"$qemu" "${acceleration[@]}" -m 4096M -smp 4 \
    -name aurora-graphical-probe -device virtio-vga-gl,xres=360,yres=800,id=video \
    -display gtk,gl=on -M q35,i8042=off \
    -device virtio-tablet-pci,display=video,head=0 \
    -audiodev none,id=audiodev0 -device intel-hda \
    -device hda-duplex,audiodev=audiodev0 \
    -device ahci,id=ahci -device ide-hd,drive=disk,bus=ahci.0 \
    -nodefaults -drive "id=disk,file=$guest/image.qcow2,if=none" \
    -nic user,mac=52:54:00:12:34:56,restrict=on,hostfwd=tcp:127.0.0.1:2223-:22 \
    -virtfs "local,path=$guest/vmshare,mount_tag=configs,security_model=mapped,readonly=on" \
    -virtfs "local,path=$guest/ssh,mount_tag=ssh,security_model=mapped,readonly=on" \
    -serial "file:$evidence/serial.log" >"$evidence/qemu.log" 2>&1 &
qemu_pid=$!
launch_pid=
cleanup() {
    if [[ -n "$launch_pid" ]]; then kill "$launch_pid" 2>/dev/null || true; wait "$launch_pid" 2>/dev/null || true; fi
    kill "$qemu_pid" 2>/dev/null || true
    wait "$qemu_pid" 2>/dev/null || true
}
trap cleanup EXIT
capture() {
    # Xvfb contains only the freshly launched disposable emulator window.
    local shot="$1"
    timeout 10 import -window root "$evidence/$shot.png" || true
}
known="$work/known_hosts"
touch "$known"
ssh_args=(-F /dev/null -o BatchMode=yes -o ConnectTimeout=5
    -o IdentitiesOnly=yes -o "UserKnownHostsFile=$known" -i "$key" -p 2223)
target=defaultuser@127.0.0.1
ready=0
for unused in {1..45}; do
    kill -0 "$qemu_pid" || exit 1
    if timeout 8 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=accept-new "$target" uname -m \
            >"$evidence/guest-arch.txt" 2>"$evidence/guest-ssh-error.txt"; then
        grep -Fx x86_64 "$evidence/guest-arch.txt"
        timeout 12 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" cat /etc/os-release >"$evidence/guest-release.txt"
        grep -Eq '^ID="?auroraos"?$' "$evidence/guest-release.txt"
        grep -Eq '^VERSION_ID="?5\.2\.1\.200"?$' "$evidence/guest-release.txt"
        ready=1
        break
    fi
    sleep 5
done
test "$ready" = 1
sleep 30
capture boot
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user --failed --no-pager >"$evidence/guest-failed.txt" 2>&1 || true
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user list-units --all --no-pager >"$evidence/guest-user-units.txt" 2>&1 || true
# Prior hosted boot showed the guest's kernel console and inactive lipstick.service.
# Official Aurora CLI guidance documents restarting the user's Lipstick service.
# This is a normal user-session recovery, not a change to authentication or policy:
# https://developer.auroraos.ru/doc/sdk/app_development/build/build_engine/cli_emulator_device
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user status lipstick.service --no-pager >"$evidence/lipstick-before.txt" 2>&1 || true
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user cat lipstick.service >"$evidence/lipstick-unit.txt" 2>&1 || true
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" loginctl list-sessions --no-pager >"$evidence/guest-sessions.txt" 2>&1 || true
if ! timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user is-active --quiet lipstick.service; then
    rc=0
    timeout 35 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user restart lipstick.service >"$evidence/lipstick-restart.txt" 2>&1 || rc=$?
    printf '%s\n' "$rc" >"$evidence/lipstick-restart-exit.txt"
    sleep 20
    capture lipstick-restart
    timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user status lipstick.service --no-pager >"$evidence/lipstick-after.txt" 2>&1 || true
    if ! timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" systemctl --user is-active --quiet lipstick.service; then
        echo 'Graphical shell is still inactive after documented user-service restart; not attempting installation.'
        exit 1
    fi
fi
# Default ADT deploy requests confirmation; do not use --silent, root, or bypass.
timeout 70 "$adt" device deploy --ip 127.0.0.1 --port 2223 --ssh-key "$key" "$rpm" >"$evidence/adt-deploy.txt" 2>&1 &
deploy_pid=$!
for i in {1..6}; do
    sleep 8
    capture "deploy-$i"
    if ! kill -0 "$deploy_pid" 2>/dev/null; then break; fi
done
rc=0
wait "$deploy_pid" || rc=$?
printf '%s\n' "$rc" >"$evidence/deploy-exit.txt"
if [[ "$rc" != 0 ]]; then
    echo 'Normal deployment did not complete; inspect the recorded guest screenshots.'
    exit 1
fi
timeout 15 ssh "${ssh_args[@]}" -o StrictHostKeyChecking=yes "$target" rpm -q io.github.romann1.ActronSmoke >"$evidence/rpm-installed.txt"
# The documented default app launch runs inside the normal sandbox.
timeout 70 "$adt" device app --ip 127.0.0.1 --port 2223 --ssh-key "$key" start io.github.romann1.ActronSmoke >"$evidence/adt-app.txt" 2>&1 &
launch_pid=$!
sleep 20
capture app
timeout 15 "$adt" device app --ip 127.0.0.1 --port 2223 --ssh-key "$key" list >"$evidence/app-list.txt"
grep -F io.github.romann1.ActronSmoke "$evidence/app-list.txt"
echo 'Standard deployment and registered app launch observed, UI taps still require visual verification.'
