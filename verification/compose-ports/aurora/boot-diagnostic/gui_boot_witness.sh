# Sourced only by verify_boot.sh with a pinned, isolated, disposable emulator.
# No deploy, application launch, clicks, configuration changes, or guest service changes.

gui_owned_forwarder() {
    timeout -k 2 4 ss -H -ltnp 'sport = :2223' > "$work/capture/gui-ss.txt" 2>/dev/null &&
        [[ "$(python3 "$here/boot_probe.py" owned "$work/capture/gui-ss.txt" "$work" "$qemu")" == yes ]] &&
        [[ "$(python3 "$here/boot_probe.py" probe 127.0.0.1)" == ssh-banner ]]
}

gui_capture_frame() {
    local label="$1" raw="$work/$1.png" ocr="$work/capture/$1-ocr.raw" dims
    # A failed capture may never reuse a previous frame. Only finite OCR result
    # crosses the boundary; no raw pixels, text, failed OCR, or window titles.
    rm -f -- "$raw" "$ocr" || return 1
    if ! gui_owned_forwarder; then
        printf '{"screen":"capture-unavailable"}\n' | tee "$out/$label.json" || return 1
        return 0
    fi
    if timeout -k 2 8 import -window root "$raw" > "$work/capture/$label-import.stdout" 2> "$work/capture/$label-import.stderr" &&
       test -s "$raw" && (( $(wc -c < "$raw") <= 8388608 )) &&
       dims=$(timeout -k 2 5 identify -format '%wx%h' "$raw" 2> "$work/capture/$label-size.stderr") &&
       [[ "$dims" == 1280x1800 ]] &&
       timeout -k 2 12 tesseract "$raw" stdout -l eng+rus --psm 11 > "$ocr" 2> "$work/capture/$label-ocr.stderr"; then
        python3 "$here/gui_boot_probe.py" screen "$ocr" | tee "$out/$label.json"
    else
        printf '{"screen":"ocr-or-capture-unavailable"}\n' | tee "$out/$label.json"
    fi
}

gui_observe_boot() {
    local label="$1" deadline=$((SECONDS + 240)) ready=0 frame
    phase="$label-forwarder"
    while (( SECONDS < deadline )); do
        if gui_owned_forwarder && (( SECONDS < deadline )); then ready=1; break; fi
        sleep 3
    done
    [[ "$ready" == 1 ]] || return 1
    phase="$label-identity"
    python3 "$here/guest_commands.py" "$adt" "$name" identity | tee "$out/$label-identity.json" || return 1
    phase="$label-display"
    # Compare fresh boot frames at bounded successive moments, even if the
    # first shows a prompt. Read only; a prompt is never dismissed.
    for frame in 1 2 3; do
        printf 'screen-sample=%s-%s\n' "$label" "$frame"
        gui_capture_frame "$label-screen-$frame" || return 1
        if (( frame < 3 )); then sleep 15; fi
    done
    gui_owned_forwarder || return 1
    phase="$label-session"
    python3 "$here/gui_boot_probe.py" snapshot "$adt" "$name" "$work/capture/$label.boot-id" | tee "$out/$label-session.json"
}

gui_normal_stop() {
    # Before stop require the exact owned forwarder; after stop require a
    # successful vendor command, disappearance of all owned vendor children,
    # and empty port observation. Never invoke reap/kill to qualify restart.
    gui_owned_forwarder || return 1
    run_capture gui-normal-stop 45 16384 "$adt" emulator stop -d "$name" || return 1
    local deadline=$((SECONDS + 45))
    while (( SECONDS < deadline )); do
        if [[ -z "$(owned_vendor_pids)" ]] &&
           timeout -k 2 4 ss -H -ltn 'sport = :2223' > "$work/capture/gui-stopped-ss.txt" 2>/dev/null &&
           [[ ! -s "$work/capture/gui-stopped-ss.txt" ]] && (( SECONDS < deadline )); then
            started=0
            printf 'normal-stop-owned-processes-and-port=cleared\n' | tee "$out/gui-normal-stop-proof.txt" || return 1
            return 0
        fi
        sleep 3
    done
    printf 'normal-stop-owned-processes-and-port=unverified\n' | tee "$out/gui-normal-stop-proof.txt"
    return 1
}

gui_cycle() {
    gui_observe_boot first-boot || return 1
    phase=normal-emulator-stop
    gui_normal_stop || return 1
    phase=normal-emulator-start
    started=1
    run_capture gui-normal-start 60 65536 "$adt" emulator start -d "$name" --ssh-port 2223 || return 1
    gui_observe_boot second-boot || return 1
    phase=distinct-boot-proof
    python3 "$here/gui_boot_probe.py" compare "$work/capture/first-boot.boot-id" "$work/capture/second-boot.boot-id" | tee "$out/distinct-boot.json" || return 1
    phase=gui-boot-diagnostic-complete
    printf 'boot-comparison=complete\napplication-installation=not-tested\napplication-execution=not-tested\n' | tee "$out/gui-boot-result.txt"
}
