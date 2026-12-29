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
