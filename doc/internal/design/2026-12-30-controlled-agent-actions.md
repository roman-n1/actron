# Controlled agent actions (P2): checkout-only verification boundary

Informed by the [competitive roadmap](2026-10-06-competitive-roadmap.md#2026-12-28--agent-native-integration-and-ecosystem-ergonomics-planned),
the isolated [protected action fixture](../../../verification/inspector-action-transport-fixture/README.md)
reuses the approved P0 read path and one local mutual TLS listener. Version 3 remains
read-only and is tested through the original official SDK adapter. Version 4 is enabled
only in the disposable opted-in JVM development host. No ordinary application source
or publication module carries action authority.

## P2 acceptance and limits

| Roadmap condition | Reproducible checkout witness |
| --- | --- |
| Separate owner-approved typed actions on existing protected session | Actual two independent app-owned Stores/one structural registry/one TLS endpoint; v3 read-only and explicit v4 local read and write grant. |
| Exact admission and terminal decision receipt | SDK synthetic Retry; pending/full, distinct actual InputId/revision, ignored and failed; abrupt frozen Store-close fault produces `Discarded(Unattributed, BeforeHandoff)` before explicit read revoke; normal owner teardown closes authority first. |
| Wrong instance, unsupported action/payload, revoked generation, replay, unapproved writes | Finite codec and request high-water, raw framing limits, exact instance/generation, no mutation on pre-reservation revoke, no authorized peer receipt after revoke. |
| Race and lifecycle | Clock and decoder block outside all grant gates; actual post-reservation revoke keeps owner-only accepted receipt, explicit SDK cancel, EOF, selected read revocation during publication, selected outbound reply terminal cut/abort, owner teardown. |
| No general effect authority or extra engine | Synthetic finite Retry/Ignore/Fail only; no raw app state, arbitrary dispatcher, remote consent, replay authority or production listener. Ordinary local actions still use the same Store. |
| Physical separation | Independently built pristine root JVM JAR and sources, 39 static seam binary identities, 34 actual same-name injections, actual protected class injection/renaming, reverse ordinary consumer code source and duplicate rejection. No Maven/BOM addition, main Gradle project, tag or upload. |

Run the exact local witness with the installed MCP SDK and JDK 21 (offline cached Gradle
dependencies):

```sh
scripts/verify_checkout_protected_actions.sh /path/to/mcp-venv/bin/python --mutations
```

The mandatory existing JVM check runs the same fixture, with named mutation controls
when pinned input paths change. CI first resolves dependencies through the two exact
unpublished standalone builds; the local and final witness runs remain offline.
No pins are regenerated. This does not claim Linux verification until that check
actually runs and passes. No changes to the ordinary runtime or required status names.

## Design constraints

- Debug runtime source is composed from an exact committed revision. Five explicit core seam
  replacements and six explicit P0 copy overlays are original/replacement SHA-pinned; other
  P0 sources are exact committed copies. The P0 read adapter Python imports are pinned.
  Any drift fails closed. A legitimate change requires independent review and re-attestation
  against the independently built ordinary artifact, not automatic pin regeneration in CI.
- One local owner grants read, then separately grants an exact typed write capability for
  one machine and connection generation. Owner revoke is definitive at the real queue
  reservation boundary, not just a preliminary permission check.
- Bounded owner-local receipt retention; `Accepted` is not committed.
  `denied` and `unknown_delivery` with no identity indicate no authorized reliable receipt;
  they do not prove rejection or justify retry. Fatal process errors are not transformed into
  receipt success; transport correlation covers accepted nonfatal returns, not crash survival.
- No decoder, clock, observer, receipt waiter or socket I/O under the grant/authority lock.
  Terminal reply selection precedes actual I/O; selected in-flight revoke aborts transport.
  Already transmitted TCP/TLS bytes cannot be recalled.
- Owner closes/revokes the action session before registry/Store teardown. An independently
  retired structural capture becomes observable as closed on the next read poll.
- The result is synthetic checkout JVM/loopback evidence. Actual third-party application
  adaptation, Android/iOS/browser and physical/cross-device operation require distinct
  review and target verification. Do not advertise a released P2 Maven API or support
  arbitrary runtime mutation.

No changes to P1 correlation, P3 offline replay/CLI or optional P4/P5 navigation scope.
