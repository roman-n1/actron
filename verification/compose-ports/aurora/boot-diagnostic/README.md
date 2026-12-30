# Isolated Aurora x86-64 boot diagnosis

This opt-in experiment does **not** build, install or execute an Actron RPM. It
is a separate source-repository-only branch workflow (`codex/actron-aurora-x64-boot-diagnostic`),
not ordinary PR CI or a release job. The previous optional full witness is
unchanged except that shared cleanup skips application stop for an empty app ID.

The full witness observed a living QEMU process but 66 successful empty ADT
architecture probes. That does not establish a booted guest, failed guest, SSH
forwarder or Actron defect. This fixture uses the same pinned official archive,
KVM API check, runtime configuration, isolated loopback-only network namespace,
Xvfb and exact-owned-process cleanup. No external traffic from the guest,
credentials, authentication bypass, real device, external listener or RPM.

The [vendor ADT 5.2.1 documentation](https://developer.auroraos.ru/doc/5.2.1/sdk/tools/adt)
defines registered-device execution, forced pseudo-terminal (`-t`), device
status, emulator configuration and SSH-port settings. We distinguish:

- QEMU executable alive but no exact owned listener on 2223: investigate startup
  or forwarding configuration. Do not attribute this to the application.
- Owned listener, no SSH banner: investigate guest boot or SSH service.
- Bounded unauthenticated SSH banner on IPv4 or IPv6 but empty ADT output:
  investigate registered-device/stdio/TTY behavior. A banner is not proof of
  successful SSH authentication or guest OS.
- Both ADT paths tested independently: exact `x86_64`, Aurora 5.2.1 OS identity,
  a known sentinel and expected command exit 23 required for **boot only**
  verification. Forced TTY accepts CRLF, not arbitrary whitespace or banners.
  Both identity commands must succeed. Finite, bounded os-release parsing
  rejects ambiguous duplicate keys, unrelated identities, and non-5.2.1 version
  prefixes. Host Linux architecture cannot qualify.

The socket probe connects only to numeric loopback addresses on the exact owned
QEMU forwarder. It sends no command or authentication and publishes only fixed
classifications, not the banner. Raw output and raw dedicated-Xvfb screenshots
stay in disposable work. Published output consists of bounded sanitized
excerpts, fixed status/identity classifications and canonical dimensions plus a
fixed display-classification enum, never free-form OCR; the
original raw identity checks are private. Device status and port configuration
are diagnostics only, never acceptance criteria. No direct SSH fallback until
vendor identity and host-key trust are independently established.

A successful boot diagnostic is **not** an Actron platform support claim, and
it does not satisfy the existing full RPM/UI witness. Linux-only owned process
checks and actual guest execution need the hosted runner; local unit tests
exercise controlled loopback and identity-classification outcomes only.

## Optional registered ADT connect-path diagnosis

The second hosted boot-only diagnostic established an owned QEMU listener and
SSH greeting on IPv4 in 35/35 probes, IPv6 refusal, and empty successful ADT
ordinary/forced-TTY commands. `localhost` resolved IPv6 first; that alone does
not prove which address ADT actually attempted. The separate
`codex/actron-aurora-x64-adt-connect-diagnostic` branch workflow uses the same
archive, KVM, isolated loopback namespace, vendor registration, key/host trust,
and cleanup. No RPM, external listener, host configuration edit or direct SSH.

Only after an owned QEMU forwarder returns an SSH greeting, it runs one ordinary
registered-device `uname -m` as a baseline and the same command once as a child
of `strace -f -qq -e trace=connect`. It never attaches to a running process and
traces no command buffers or reads. Raw trace and command streams remain in
disposable work, excluded from public artifacts. A finite parser publishes fixed
counts only: loopback IPv4/IPv6 target connects, refused, in-progress (not a
successful asynchronous connection), other error, other-address attempts, and other-port attempts (without publishing
port numbers). An undecodable IP connect makes the trace incomplete, including
when its port is not 2223.
It does not publish PIDs, addresses outside the fixed endpoints, raw trace,
private data or arbitrary stdout/stderr. Denied, truncated, interrupted or
unrecognized trace cannot establish that no target was attempted.

This workflow may succeed when the *diagnostic capture* is complete, including
when it establishes no target connect. Its `boot-result.txt` always says
`boot=unverified` and `app_execution=not-tested`; it cannot replace either the
boot-only identity gate or the full RPM/UI witness. If tracing is denied, stop;
no retry, broader permissions or alternative authentication. A later private
IPv4-only resolver comparison is warranted only if actual trace evidence shows
that ADT exclusively attempts the refused IPv6 route, with no IPv4, other-address
or other-port attempts; it is not part of this
change.

### Registered ADT local stdin lifetime

The prior exact run returned a complete trace with one IPv4
`EINPROGRESS`, zero IPv6 connects and no other endpoints. Both traced and
untraced invocations exited zero with empty stdout. A separate SSH-banner
probe established an owned IPv4 forwarder; it did not identify the guest.

This experiment compares three invocations of the same official registered
ADT command after the owned IPv4 banner: a pipe closed immediately, an open
but empty pipe, and a pipe closed immediately again. The earlier real
diagnostic used /dev/null; this matched control varies only pipe lifetime. No input bytes are sent and no authentication,
host trust, resolver, port, guest or vendor configuration is changed. Each
child has a private process group, a twelve-second deadline and a bounded
stdout/stderr capture. The report exports fixed classifications only, not
command output, diagnostics, raw trace content or credential values. The
identical finite report is emitted in the job log and artifact.

An exact successful architecture response is not a boot witness. For a
successful mode, follow with the existing strict OS identity and deliberate
exit-23 command witness. If the architecture succeeds only while stdin is
open, this supports but does not prove a local EOF-lifetime hypothesis;
compare the final closed control. A timeout, empty stdout, incorrect OS
identity, or absent command marker is not a boot proof. Even if the guest
identity is verified, no application runs in this separate diagnosis.

`test_stdin_probe.py` exercises real local child processes in both modes,
timeout/output bounds, redaction, and the independent identity controls.
The distinct push-only workflow keeps all existing official archive,
network namespace, ownership, and cleanup safeguards. It does not rerun
an earlier workflow or alter required checks.


### First-boot GUI comparison (optional, boot-only)

The previous package witness proved the registered guest identity and explicit
RPM absence after one silent deployment, not installation. Aurora SDK
5.2.1.200 [release notes](https://developer.auroraos.ru/release_notes/sdk_mb2_5.2.1.200)
document a first-boot developer-mode issue and a normal emulator restart as the
vendor remedy. That does not establish the reason for this deployment failure.
The [project-launch guide](https://developer.auroraos.ru/doc/5.2.1/sdk/app_development/work/launch)
requires pre-existing permission for silent installation; ordinary deployment
is separately documented in the [ADT reference](https://developer.auroraos.ru/doc/5.2.1/sdk/tools/adt).

The optional `gui-boot` lane builds no bridge or RPM and deploys nothing. It
compares the same owned, isolated official emulator before and after **one**
normal ADT stop/start, only after the old vendor children and port have cleared.
Strict registered identity/output-oracle checks run on both boots; the private
kernel boot IDs must differ, but neither ID is exported. Each phase captures
three fresh actual Xvfb frames with English/Russian OCR, no clicks, and reads
only finite advisory `systemctl --user show`/`loginctl` state. Boot and session
facts alone are not GUI proof. Three distinct exact launcher labels establish
only `launcher-labels-observed`; auth/lock prompts, boot errors, malformed or
unrecognized screens remain non-ready observations and are never dismissed.
Neither screenshots nor OCR nor vendor output are exported; only finite
classifications and shared ownership/cleanup evidence leave the runner.

A successful diagnostic means the comparison ran, not that GUI readiness,
developer-mode settings, installation or Actron execution were verified. The
test changes no developer-mode, package permissions, credentials, trust or
services. A future ordinary deployment needs its own authorization and actual
visible exact-package prompt; no blind click or authentication bypass.
