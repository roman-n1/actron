# Aurora Compose smoke with Actron

This opt-in experiment builds the same Actron state machine used in the native
host fixture and displays its callbacks in the vendor Compose UI. It is not a
production Aurora target, API, or publication.

The official Compose sample's older Kotlin runtime and the native Actron
runtime are built separately. The Aurora toolchain links the real Actron
archive into a private shared library with two C exports and hidden Kotlin
symbols. The UI loads that RPM-private library, starts work on a C worker,
and renders its ordered phase and completion notifications on the Compose
owner. No production Gradle toolchain changes or fallback state simulation.

The GitHub workflow builds x86_64 and aarch64 separately on Docker-enabled Linux.
It first runs the queue contract with a deliberate C test double, then builds
the real Kotlin/Native fixture from the pinned Actron revision and stages the
matching bridge into the RPM. It requires the bridge path to be present in
the signed RPM. The fixture's source, SDK and architecture are in the artifact
provenance file. No production signing credential is used.

To verify on a matching Aurora target, install the signed RPM with Aurora
ADT and start `io.github.romann1.ActronComposeSmoke`. Select **Run** twice;
each run must display its own `Idle → Loading → Done` and **Actron verified**.
The completed counter must advance to 2. A built RPM or Linux-only smoke is
not evidence that the Aurora target actually ran.

## Optional x86-64 guest witness

The separate `aurora-compose-actron-x64-guest.yml` workflow is deliberately
opt-in (push only to source repository branch `codex/actron-aurora-x64-guest-witness`); it is not
another mandatory platform check. It uses a standard Ubuntu x86-64 GitHub
runner and first requires an actually accessible KVM device (API version 12).
The [official standalone 5.2.1 Linux archive](https://developer.auroraos.ru/downloads/standalone_emulator/5.2.1.200/linux)
is downloaded directly and checked against the published vendor MD5, pinned
SHA-256 and exact length. The unchanged offline installer registers its own
`emulator-5.2.1.200`; no shell-alias, interactive response, or update is used. The existing
pinned native fixture / SDK signing and validation path is reused unchanged.
The guest runs in a newly isolated loopback-only network namespace with a local
Xvfb display, no real device/account, external listener, or production secrets.

Success requires independently identified Aurora guest OS and x86-64 architecture,
installation of the signed RPM, and the original real Actron bridge hash inside
the guest. OCR locates the actual visible Run button on each fresh frame and
requires `Runs: 0` with `Ready`, then `Runs: 1` and `Runs: 2` each with
`Actron verified` and the complete ordered `Idle → Loading → Done` phase list.
Ambiguous/missing labels, a stale count, incorrect order, unavailable KVM, failed
vendor download/checksum/boot/install, or blank render fail rather than skip.
The fake-CLI shell tests and synthetic OCR negative tests run separately; they
do not prove guest boot. The boot gate retries even a successful empty or
incorrect ADT response and accepts only exact nonempty `x86_64` output before
the bounded deadline. Each probe retains its actual exit and bounded sanitized
stdout/stderr; `guest-arch.txt` is written only on positive acceptance.
Vendor versions and other named guest evidence reuse the sanitized diagnostic
excerpts; identity checks still use the original private disposable captures.
`primary-result.txt`, `phase-status.tsv` and `final-status.txt` retain the
original phase/exit and separate cleanup outcome even when cleanup fails.
Cleanup stops/reaps only the disposable session's own executables (Linux
pidfd, exact work-directory identity) and timeout child, and copies a bounded
sanitized excerpt of vendor logs from disposable directories, never a config,
key, environment or user profile dump. No current guest run is inferred from
the former installer success and empty architecture output.
Retain the three visible frames, input hashes, guest OS and deployment evidence
as the proof; do not infer guest execution from packaging or host linkage.

This witness is limited to the exact verification fixture, not a released
Kotlin/Native Aurora target or general compatibility claim.

### Held-stdin x86-64 guest witness (experimental, verification-only)

The separate push-only `codex/actron-aurora-x64-held-guest-witness` workflow
preserves the pinned native bridge and signed RPM build and the disposable
loopback-only KVM/QEMU fixture. It changes no application code or production
artifact.

On the previous real stdin diagnostic, closed/held/closed pipe produced
empty/exact x86-64/empty; the strict Aurora 5.2.1 identity passed, but the
combined shell/exit-23 control did not. The new fixture uses the same
bounded open, empty local pipe for ordinary registered ADT remote commands.
Before deployment, it requires owned loopback forwarding with SSH banner,
exact architecture, strict OS identity, and either the original exact
marker/exit-23 control or both a direct echo exact marker/exit-0 control
and a direct false empty/exit-1 control. Each control is reported separately.
A false returning exit zero, a missing marker, timeout, malformed identity,
or incomplete command cannot establish the alternative witness.

The fixture then requires successful deployment of the pinned-build signed RPM,
exact installed package name and bridge SHA-256, three freshly OCR-verified
screens (Ready/0, verified ordered phases/1 and /2) and two real clicks.
It retains the prior exact child ownership and cleanup rules. Output is
restricted to fixed classifications and identities/hashes of synthetic build
inputs; remote stdout/stderr, rejected frames, pixels, OCR and vendor logs
remain private in the disposable work directory. The old diagnostic and
workflow are not rerun or weakened. Local tests use a fake executable
through the actual production command entry; only a new actual hosted
guest execution can verify this platform.

### Independent output-oracle guest witness (experimental)

The actual held-stdin run on the prior witness established exact x86-64
and Aurora 5.2.1 identity and exact direct echo output, but ADT reported
exit zero for both the legacy exit-23 control and direct false. Neither
is a successful status witness. ADT status fidelity remains unverified.

The new separate `codex/actron-aurora-x64-output-oracle-witness` workflow
preserves the full application witness and requires independent read-only
content evidence. After strict identity, `sha256sum /etc/os-release` must
match the SHA-256 of exactly the bytes from the earlier successful
`cat /etc/os-release`. For the same file, a present ASCII literal is chosen
among validated identity-key names and its positive matching-line count is
computed from the cat bytes; direct `grep -F -c -e` must return precisely
that number. A newly generated bounded alphanumeric challenge absent in
those bytes must return precisely a nonempty zero count. No shell is used.
Both count outputs, their completed states, no stderr and valid statuses
are required; a negative count may report status 1 or normalized 0 because
the independent output explicitly says zero. Missing, truncated,
wrong or additional output, unexpected status, stderr and timeout fail
closed. The challenge, exact file bytes and raw output never appear in
reports. Legacy/positive/negative status witnesses remain separately
reported; the validated-output mode makes no claim that ADT transports
the remote exit code. This is a content witness under the pinned, trusted
ADT/emulator assumption, not cryptographic remote attestation against a
malicious transport that can fabricate all responses.

Deployment and application startup report only ADT completion, never
installation/start verification. The existing required postconditions
remain: exact installed RPM, exact bridge SHA, three fresh verified UI
screens and two real clicks, with strict owned cleanup. A green local
fake ADT test is not a guest execution.

### Explicit RPM deployment postcondition (experimental)

The actual output-oracle guest run verified strict guest identity, then ADT
reported completed deploy (exit zero), but one immediate custom-format RPM
query did not verify installation. That is not deployment proof. The
historical Qt fixture had a different PackageKit authentication failure
and inactive graphical session; it does not establish the present cause.

The separate `codex/actron-aurora-x64-package-proof-witness` workflow keeps
the signed RPM, held-open ADT transport, output oracle and actual UI proof.
Before the single documented ADT silent deployment it requires a positive
ordinary query of installed `rpm` itself (one safe x86-64 package identity)
and the exact RPM message `package <fixture-id> is not installed` on stdout
or stderr alone, with completed state and status 0 or 1. Each read-only RPM query is invoked with command-local `env LC_ALL=C` only; no system locale or other settings are altered. Empty output or
an unrecognized/localized message cannot establish absence. A contradictory
custom-format baseline prevents deployment. The exact user-service states
are recorded only as diagnostic classifications; no services, developer
settings, credentials, trust or permissions are changed.

The deploy result reports ADT completion and finite diagnostics only; a
known authorization-error phrase stops the witness, without asserting a
root cause. Otherwise the test performs at most five **read-only** query
attempts in a 60-second decision budget (plus bounded process cleanup), never re-deploying. Ordinary
`rpm -q <id>` must return precisely the signed filename without `.rpm`;
independent `rpm -qf <installed-bridge-path>` must return the same exact
NEVRA (clean status/output). The old `--qf` query remains a diagnostic
comparison; formatting failures cannot stand in for proof. An explicit
contradiction or conflicting package identity fails closed. Each returned
state, status and finite classification is reported, not raw content.
A positive pair is still followed by the unchanged exact installed
bridge SHA-256 and real UI 0→1→2 witness. These postconditions, not ADT's
exit code, establish package installation and execution. If the stock
guest does not allow silent deployment, it remains a blocker; this
experiment does not enable it or retry with changed privileges.
