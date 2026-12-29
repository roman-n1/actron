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
