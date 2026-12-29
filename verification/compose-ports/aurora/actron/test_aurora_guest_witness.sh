#!/usr/bin/env bash
# Deterministic fake-CLI negative controls; does not launch a guest or require KVM.
set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$here/aurora-guest-witness-support.sh"
test_root=$(mktemp -d "${TMPDIR:-/tmp}/aurora-witness-tests.XXXXXXXX")
test_root=$(cd "$test_root" && pwd -P)
trap 'rm -rf -- "$test_root"' EXIT
real_rm=$(command -v rm)

fail() { echo "FAIL: $*" >&2; exit 1; }

setup_case() {
    work=$(mktemp -d "$test_root/aurora-x64-guest.XXXXXXXX")
    out=$(mktemp -d "$test_root/evidence.XXXXXXXX")
    mkdir -p "$work/capture" "$work/extracted" "$work/home" "$work/config" "$work/cache"
    export FAKE_PLAN="$work/plan" FAKE_COUNTER="$work/counter"
    name=emulator-fixture
    id=fixture
    started=0
    app_pid=''
    adt="$test_root/fake-adt"
    phase=guest-arch
    printf 'phase\tcommand_exit\tresult_exit\tstdout_bytes\tstderr_bytes\n' > "$out/phase-status.tsv"
}

cat > "$test_root/fake-adt" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
count=0
[[ ! -f "$FAKE_COUNTER" ]] || read -r count < "$FAKE_COUNTER"
count=$((count + 1))
printf '%s\n' "$count" > "$FAKE_COUNTER"
item=$(sed -n "${count}p" "$FAKE_PLAN")
case "$item" in
    empty|'') exit 0 ;;
    wrong) printf 'aarch64\n' ;;
    nonzero) printf 'x86_64\n'; echo 'synthetic transport error' >&2; exit 7 ;;
    mixed) printf 'banner\nx86_64\n' ;;
    valid) printf 'x86_64\n' ;;
    hang) sleep 10 ;;
    oversized) printf 'x86_64\n'; python3 -c 'print("x"*5000)' ;;
    *) exit 99 ;;
esac
FAKE
chmod +x "$test_root/fake-adt"

setup_case
printf 'empty\nwrong\nnonzero\nmixed\nvalid\n' > "$FAKE_PLAN"
wait_for_guest_arch 10 0
test "$(cat "$FAKE_COUNTER")" = 5 || fail "premature boot acceptance"
cmp -s "$out/guest-arch.txt" <(printf 'x86_64\n') || fail "wrong identity"
test ! -s "$out/guest-arch-attempt-001.stdout" || fail "empty probe changed"
grep -Fxq 'aarch64' "$out/guest-arch-attempt-002.stdout" || fail "wrong architecture diagnostic missing"
grep -Fxq 'synthetic transport error' "$out/guest-arch-attempt-003.stderr" || fail "nonzero probe stderr missing"
awk -F '\t' '$1=="guest-arch-attempt-001" && $2==0 && $4==0 {a=1} $1=="guest-arch-attempt-003" && $2==7 {b=1} $1=="guest-boot" && $2==0 {c=1} END{exit !(a&&b&&c)}' "$out/phase-status.tsv" || fail "probe status ledger"
echo 'PASS: empty, wrong, nonzero with valid text and mixed output rejected; late exact valid guest identity accepted'

setup_case
printf 'empty\n' > "$FAKE_PLAN"
begin=$SECONDS
rc=0
wait_for_guest_arch 2 1 || rc=$?
test "$rc" = 124 || fail "empty deadline exit=$rc"
test ! -e "$out/guest-arch.txt" || fail "empty probe fabricated evidence"
(( SECONDS - begin <= 4 )) || fail "empty deadline exceeded"
awk -F '\t' '$1=="guest-boot" && $2==124 {ok=1} END{exit !ok}' "$out/phase-status.tsv" || fail "missing timeout ledger"
echo 'PASS: persistent successful empty CLI cannot pass and terminates at the bounded deadline'

setup_case
printf 'hang\n' > "$FAKE_PLAN"
begin=$SECONDS
rc=0
wait_for_guest_arch 1 0 || rc=$?
test "$rc" = 124 || fail "hanging command deadline exit=$rc"
test ! -e "$out/guest-arch.txt" || fail "hanging command fabricated evidence"
(( SECONDS - begin <= 4 )) || fail "command timeout exceeded"
awk -F '\t' '$1=="guest-arch-attempt-001" && $2!=0 {ok=1} END{exit !ok}' "$out/phase-status.tsv" || fail "command timeout not logged"
echo 'PASS: actual hanging fake CLI command is bounded and status recorded'

setup_case
printf 'oversized\n' > "$FAKE_PLAN"
rc=0
run_capture oversize 3 4096 "$adt" device exec -d "$name" -- uname -m || rc=$?
test "$rc" = 125 || fail "truncated successful evidence accepted"
grep -Fq '[bounded diagnostic excerpt]' "$out/oversize.stdout" || fail "bounded diagnostic not marked"
test ! -e "$out/guest-arch.txt" || fail "truncated probe fabricated proof"
printf 'x86_64\n' > "$out/guest-arch.txt"
rc=0
wait_for_guest_arch 2 0 || rc=$?
test "$rc" = 70 || fail "stale proof accepted"
echo 'PASS: truncated output fails closed and existing proof cannot be reused'

setup_case
printf 'QEMU: KVM device unavailable\npassword=SYNTHETIC-PRIVATE-PASSWORD\n-----BEGIN PRIVATE KEY-----\nSYNTHETICPEM1234567890\n-----END PRIVATE KEY-----\n' > "$work/extracted/qemu.log"
printf 'SYNTHETIC-CONFIG-SECRET\n' > "$work/config/config.toml"
printf 'SYNTHETIC-OUTSIDE-SECRET\n' > "$test_root/outside.txt"
ln -s "$test_root/outside.txt" "$work/extracted/emulator.log"
collect_vendor_logs
grep -Fq 'QEMU: KVM device unavailable' "$out/vendor-log-tails.txt" || fail "useful vendor error lost"
if grep -Eq 'SYNTHETIC|PRIVATE KEY|password=' "$out/vendor-log-tails.txt"; then fail "credential or external file included"; fi
python3 -c 'print("token=x\n"*100)' > "$work/capture/redaction-input"
safe_log "$work/capture/redaction-input" "$out/redaction-bounded.txt" 128 tail
(( $(wc -c < "$out/redaction-bounded.txt") <= 128 )) || fail "redaction expanded diagnostic beyond limit"
grep -Fq '[bounded diagnostic excerpt]' "$out/redaction-bounded.txt" || fail "bounded redaction not marked"
echo 'PASS: useful bounded vendor log retained, credential/PEM/config/symlink contents excluded'

# Exercise the exact production capture/publish/validation statements with a
# fake vendor/guest. Valid identities plus private lines may never bypass safe_log.
setup_case
cat > "$test_root/fake-identities" <<'FAKE'
#!/usr/bin/env bash
case "$*" in
    *--version*) echo 'synthetic vendor version 1.0' ;;
    *--emulators-only*) echo 'emulator-fixture localhost:2223' ;;
    */etc/os-release*) printf 'NAME="Aurora"\nVERSION="5.2.1.200"\n' ;;
    *rpm\ -q*) echo 'fixture-0.1-1.x86_64.rpm' ;;
    *sha256sum*) echo '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  /usr/share/fixture/lib/libactron_aurora_bridge.so' ;;
    *) exit 99 ;;
esac
printf 'password=SYNTHETIC-PRIVATE-IDENTITY\n'
FAKE
chmod +x "$test_root/fake-identities"
adt="$test_root/fake-identities"
qemu="$adt"
rpms=("$work/fixture-0.1-1.x86_64.rpm")
expected_bridge=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
witness="$here/verify-aurora-x64-guest.sh"
# These are the six production identity sections, not a second implementation.
{
    sed -n '/^run_capture vendor-qemu-version /,/^test -s .*qcow2/p' "$witness" | sed '$d'
    sed -n '/^run_capture emulator-list /,/^phase=emulator-config/p' "$witness" | sed '$d'
    sed -n '/^run_capture guest-os-release /,/^phase=deploy/p' "$witness" | sed '$d'
    sed -n '/^run_capture installed-rpm /,/^# This command runs the application/p' "$witness" | sed '$d'
} > "$work/identity-production.sh"
source "$work/identity-production.sh"
for identity in vendor-qemu-version vendor-adt-version emulator-list guest-os-release installed-rpm installed-bridge-sha256; do
    test -s "$out/$identity.txt" || fail "missing named evidence $identity"
    grep -Fq 'SYNTHETIC-PRIVATE-IDENTITY' "$work/capture/$identity.stdout" || fail "private fixture absent from raw $identity"
    if grep -Fq 'SYNTHETIC-PRIVATE-IDENTITY' "$out/$identity.txt"; then fail "raw private identity published in $identity"; fi
done
if grep -R -Fq 'SYNTHETIC-PRIVATE-IDENTITY' "$out"; then fail "private identity published in artifact"; fi
echo 'PASS: all six named production identity artifacts exclude private additional lines'

# Force an rm error with a fake command; no real user directory is removed.
mkdir -p "$test_root/fake-bin"
cat > "$test_root/fake-bin/rm" <<'FAKE'
#!/usr/bin/env bash
echo 'synthetic Directory not empty' >&2
exit 73
FAKE
chmod +x "$test_root/fake-bin/rm"
for primary in 42 0; do
    setup_case
    rc=0
    (
        export PATH="$test_root/fake-bin:$PATH"
        trap 'finish_witness "$?"' EXIT
        exit "$primary"
    ) || rc=$?
    expected=42
    (( primary != 0 )) || expected=1
    test "$rc" = "$expected" || fail "cleanup masked primary=$primary exit=$rc"
    grep -Fxq 'primary_phase=guest-arch' "$out/final-status.txt" || fail "primary phase lost"
    grep -Fxq "primary_exit=$primary" "$out/final-status.txt" || fail "primary exit lost"
    grep -Fxq 'cleanup_exit=1' "$out/final-status.txt" || fail "cleanup failure hidden"
    grep -Fxq "final_exit=$expected" "$out/final-status.txt" || fail "final status contradictory"
    grep -Fq 'synthetic Directory not empty' "$out/cleanup-rm-3.log" || fail "rm diagnostic discarded"
    "$real_rm" -rf -- "$work"
done
echo 'PASS: original failure survives cleanup error; clean primary cannot hide cleanup failure'

setup_case
(
    trap 'finish_witness "$?"' EXIT
    exit 0
)
test ! -e "$work" || fail "successful cleanup left owned work"
grep -Fxq 'cleanup_exit=0' "$out/final-status.txt" || fail "successful cleanup misreported"
echo 'PASS: successful cleanup is verified separately'

setup_case
started=1
printf 'nonzero\nnonzero\n' > "$FAKE_PLAN"
rc=0
(
    trap 'finish_witness "$?"' EXIT
    exit 42
) || rc=$?
test "$rc" = 42 || fail "stop failure masked primary exit"
grep -Fxq 'cleanup_exit=1' "$out/final-status.txt" || fail "failed stop hidden"
awk -F '\t' '$1=="cleanup-app-stop" && $2==7 {a=1} $1=="cleanup-emulator-stop" && $2==7 {b=1} END{exit !(a&&b)}' "$out/phase-status.tsv" || fail "failed stop status lost"
test ! -e "$work" || fail "failed stop prevented owned work cleanup"
echo 'PASS: failed stop commands recorded separately while bounded cleanup preserves primary result'

setup_case
started=1
id=''
printf 'valid\n' > "$FAKE_PLAN"
(
    trap 'finish_witness "$?"' EXIT
    exit 0
)
if grep -Fq 'cleanup-app-stop' "$out/phase-status.tsv"; then fail "boot-only cleanup attempted app stop"; fi
grep -Fxq 'cleanup_exit=0' "$out/final-status.txt" || fail "boot-only cleanup failed"
echo 'PASS: shared cleanup for boot-only fixture does not invoke application stop'

setup_case
sleep 30 &
app_pid=$!
tracked="$app_pid"
owned_app_child || { kill "$tracked" 2>/dev/null || true; fail "tracked child identity lost"; }
begin=$SECONDS
reap_app_child
(( SECONDS - begin <= 5 )) || fail "tracked child reap exceeded bound"
if kill -0 "$tracked" 2>/dev/null; then fail "tracked child not terminated"; fi
echo 'PASS: only directly tracked shell child reaped within bounded window'

# Linux-only process identity witness: on the actual hosted runner a copied
# disposable executable is reaped, and an unrelated test child is untouched.
# Mac fake-CLI tests explicitly do not claim this Linux /proc/pidfd check.
if [[ "$(uname -s)" == Linux ]]; then
    setup_case
    cp "$(command -v sleep)" "$work/owned-sleep"
    "$work/owned-sleep" 30 &
    owned=$!
    sleep 30 &
    unrelated=$!
    # Wait until each exec has happened, bounded to this own synthetic process.
    for attempt in 1 2 3; do
        if owned_vendor_executable "$owned" >/dev/null; then break; fi
        sleep 1
    done
    owned_vendor_executable "$owned" >/dev/null || { kill "$owned" "$unrelated" 2>/dev/null || true; fail "owned test exec not observed"; }
    reaped=0
    reap_vendor || reaped=$?
    kill -0 "$unrelated" 2>/dev/null || fail "unrelated test executable was killed"
    kill "$unrelated" 2>/dev/null || true
    wait "$unrelated" 2>/dev/null || true
    wait "$owned" 2>/dev/null || true
    test "$reaped" = 0 || fail "owned executable not reaped"
    [[ -z "$(owned_vendor_pids)" ]] || fail "owned executable still alive"
    echo 'PASS: Linux pidfd reaps exact owned executable and leaves unrelated process untouched'
else
    echo 'NOT RUN locally: Linux /proc/pidfd ownership witness requires the Linux CI host'
fi
