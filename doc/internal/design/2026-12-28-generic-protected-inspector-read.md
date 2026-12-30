# Generic protected Inspector metadata read (local design)

P0 of the competitive tooling roadmap. Baseline is a disposable local integration of #308
(`aae8bb957444c19ce86e000f8cb462ddc68ac465`) and #310 (`c260bac0483221261615bd5a1e70f56e7ec2b79b`).
The product goal is a separate application with two real Stores, protected read-only access
and one common session implementation, not another Weather-specific protocol or a public API.

## Ownership and security contract

- One authenticated connection owns exactly one negotiating/pending/attached/closed read
  session. The session, not a transport or an application, owns the admission and demand
  state. Peer authentication is outside this seam. Negotiation alone delivers neither a
  vocabulary nor a snapshot. A malformed message, demand before approval, disconnect or
  denial cancels only that pending request. Only an independent local owner can decide the
  exact opaque request (identity, not string equality); old decisions cannot approve a successor.
- A small endpoint owns the application-specific authorization capability. Weather keeps its
  current router and v1/v2 payloads. Generic metadata keeps the existing
  `OwnerApprovedMetadataGroup` / `MetadataGroupWire` and per-instance watermarks. The generic
  endpoint creates the owner-selected group only after the local grant. No duplicate state
  reduction, global discovery, raw context, action execution, replay effects or cached access
  after revoke. An attachment has a single close responsibility.
- One valid NEXT drains at most one bounded frame. No application or socket work on the Store
  owner thread; encoding and delivery are on the reader. A read already admitted before revoke
  can have bytes in flight: revocation prevents subsequent acquisition, not recall of delivered
  data. Closing one attachment keeps unrelated machines usable; closing the session removes all.
- Existing Weather format and browser/Android/iOS witness stay wire-compatible. Shared
  verification sources are neutral and linked only to test source sets. No runtime publication,
  dependency on Weather from the generic consumer, or new public API. The group format keeps
  exact structural vocabulary and bounds; oversized responses fail closed before delivery.
- The next transport step is local mutually authenticated TLS, one bounded request/response
  per demand with read and write/owner-decision deadlines. Use existing trusted-peer demo
  mechanics, not arbitrary remote addresses, credentials or application deployment. The
  generic JVM application's local owner command channel is separate from network/MCP. No
  live external grant or write capability in this task.

## Evidence to earn before any PR

1. Existing Weather session + mutual TLS and separate generic consumer tests green on the
   exact integration baseline. Refactoring preserves previous allowed/denied/invalid/revoke paths.
2. New generic session test drives two real consumer Stores: no observations or grants before
   owner grant, independent states/ordinals, dropped frames while reader idle, first revoke
   leaves second live, close/reconnect rejects stale decision; malformed version/demand and
   oversized frame fail closed without releasing another session. Exercise actual read format
   and source boundary, not a duplicate fake reducer. Check explicit source mutations for stale
   grant, pre-consent demand, continued read after close and incorrect group release.
3. Actual mutually authenticated TLS client/consumer with refusal and fresh grant, untrusted peer
   cannot reach owner, ordinary large-frame/slow/disconnected peer isolation. Then official MCP
   client against separate app and same validated metadata reader; prove production artifact exclusion.
4. Check relevant Kotlin JVM and portable Weather JS/Wasm tests, formatting and static analysis;
   exact hosted required CI when serial parent stack is merged. No 1.0 claim. Independent design
   and implementation review is not yet run (no authorized fresh reviewer in this session); high-risk
   evidence must remain open until reviewed. No additional PR while serial queue parents are open.

## Local evidence (2026-12-28)

- Baseline targeted Weather session/mutual TLS and separate local consumer tests passed.
- Extracted `ReadSessionControl` and `ReadOnlyMessageSession` into a shared verification-only
  source set. Weather is an endpoint adapter preserving exact wire metadata. New group endpoint
  is another adapter; it reads `MetadataGroupWire` and fails closed before delivering more than
  64 KiB, releasing every attachment. No public Store changes.
- New tests first compiled red (missing endpoint), then ran green against two actual independent
  `ConsumerMachine` instances; group revocation and reconnection, exact request identity, per-store
  gaps and no raw context. A separate bounded group test rejects oversized structural snapshots.
  After restoring each of four named source mutants all 11 targeted JVM tests passed (2 group,
  1 original consumer, 3 original message, 4 TLS, 1 packaging); ktlint green. Mutations removed
  exact-request identity, permitted demand before owner grant, omitted release on close, and
  skipped the size bound; each compiled and failed the appropriate real test. This is not a
  whole-library mutation score. Logs are local to the checkout; no PR yet.
- Browser wire compile initially stopped on offline dependency metadata; standard Gradle online
  compile with shared control source succeeded. Android test/opt-in-source inclusion is being
  checked separately; no new native/device claim.

## Remaining transport design

The existing JVM/Android `ProtectedOfflineWeatherViewer` controls TLS and reads a fixed
four-byte version then one-byte demand. Extract a shared JVM read server with a typed
`ReadOnlyMessageSession<R>` factory, an explicit local approval capability and an observation
framing adapter. Retain the old Weather response bytes; metadata uses a bounded length-prefixed
JSON response (admission stays one byte). A client validates length before allocation. No payload
may be read without local owner consent. Treat stream order as server processing order; a client
cannot infer a grant until it receives Attached. Prefer an interruptible, deadline-bounded owner
wait and ensure a closed/malformed pending connection cannot retain approval or an attachment;
if approving concurrently, any already admitted observation can be in flight, never promise recall.
Bound writes with an owned close/cancel deadline (socket SO_TIMEOUT only bounds reads), and
ensure unrelated readers and Stores are not blocked by a stalled recipient. Keep thread/socket
ownership in the transport, not the common session or group. Verify actual TLS with two real Stores,
invalid peer/unsupported negotiation/denial/reconnect, malformed demand and close; then an actual
separate JVM process and official MCP client using the existing structural reader, not new parsing.
Ensure owner grant acquires both attachment resources atomically or unwinds partial acquisition.
Existing Weather Android opt-in and test sources require explicit addition of neutral common/JVM
sources; never add them to ordinary app sources. Existing browser Kotlin/JS witness direct compiler
must include the neutral control file. Default APK and regular JVM jars must exclude the shared
verification classes. A fresh independent Goldfish review of these security boundaries is still open.

## Shared protected stream evidence

The Weather and metadata providers now use `ProtectedReadStream`. Mutual TLS checks are done
before any session is opened. Pending approval is a local callback on a cancellable future; the
socket is monitored for premature demand/EOF until the owner's response is consumed. The
session still alone authorizes attachment. Owner callbacks must be interruptible and may not
construct the group themselves before returning approval. The group endpoint factory handles
acquisition after consent and must unwind partial grants. Existing Weather observation bytes
are unchanged; group frames have an independently checked 1..64 KiB length prefix.

Actual two-Store TLS test rejected an untrusted client before consent, denied a fresh request,
rejected an early demand while the local owner waited, proved no observation while pending,
then read independent states, revoked one and followed the other, closed and reconnected.
Malformed size 0 and 65537 rejected before body allocation. A real slow-reader test exposed a
transport problem (12-second TimeoutException while the peer stayed open): `SSLSocket.close()`
can wait for graceful TLS close. Using abortive close (`SO_LINGER=0`) only on the watchdog
write deadline fixed it on this Mac: the provider exited and released all three attachments
before the peer disconnected. This is measured JVM evidence, not a promise for every platform.
The two stream mutants (accepting pending demand, removing length bound) compiled and failed
real tests; prior four session/group mutants remain distinct. On original sources all 15 targeted
JVM tests green (3 group TLS, 2 group state, 1 prior consumer, 3 Weather message, 4 Weather TLS,
1 reverse TLS, 1 packaging), and Android default/opt-in compile is being repeated after extraction.
No external application/MCP TLS trial or independent design/implementation review yet.

### Next separate-process witness

Use a new opt-in JVM consumer root with the same two `ConsumerMachine` instances; bind only
127.0.0.1 and accept a preselected test peer with disposable certificates. Local stdin is the
owner, with explicit grant/deny/revoke/toggle/end commands, never available to the MCP process.
The approval callback only returns a bounded local decision; install the group after the exact
grant, unwinding partial acquisitions. For a Python official MCP acceptance, add a thin persistent
TLS snapshot source beside `UnixSnapshotSource`, fixed loopback and explicit private test peer
identity, standard certificate/hostname verification, 1..65536 length bound before allocation.
Its local observation state only mirrors Pending/Attached/Closed; while pending it returns an
empty observing snapshot rather than sending NEXT, never grants itself. No automatic reconnect
or stale cache after close. Reuse `GroupReader` and `decode_group` unchanged, preserving exact
per-instance watermarks/validation and MCP read-only tools. The independent verification driver
creates disposable certs/keys in a private temp directory, controls the JVM owner's stdin only,
and drives the official MCP stdio SDK. Record actual separate process, denied/approved/revoked,
gaps, no raw context or action capability, ordinary artifact exclusion and tests/mutations. Keep
certificate details out of logs and delete temporary private material. No actual user account or
remote external address involved.

## Separate JVM and SDK evidence (local)

The separate JVM owner and genuine Python SDK connected over selected mutual TLS. Both wrong
client and wrong server identities were rejected before the local owner received a request.
The SDK observed an empty group while Pending, explicit deny, fresh grant, two distinct real
machine instances and bounded history/gaps, one-instance revocation while the other continued,
session closure and fresh consent. An initial owner command could be completed before a pending
request existed and then waited until it timed out; the real separate-process witness reproduced
that error. The owner now creates a per-connection local decision token only when the exact
request arrives, rejects early and stale local tokens, and does not report grant until the
attachment is actually created. The real witness failed when token equality was deliberately
removed. The Python persistent TLS reader reuses `GroupReader`/`decode_group`, validates declared
length before reading, does not send NEXT while Pending, and closes on schema or watermark
rejection. Three named Python mutations (premature demand, unchecked bound, missing terminal
close) were detected. Final restored 30 Python tests, both separate JVM SDK witnesses (Unix and
mutual TLS), and ktlint passed. The JVM JAR excludes both verification packages. No published
API or generic Android/iOS/browser evidence yet; the P0 roadmap accepts actual JVM/Android first,
therefore P0 as a whole remains open.

## Android non-Weather consumer acceptance plan

Use a **separate opt-in** Android demo module with unique application ID; only an explicit Gradle
verification property includes it in settings. Its ordinary release contains the same two application machines, and its manifest/dependencies do not
include the listener, read registry or developer screen. Its debug fixture reuses the exact
neutral structural group, common session, TLS stream, local owner consent and two ConsumerMachine
instances from the JVM proof; no Weather dependency or second protocol. The app composition root
owns the two IDs. Use one explicit on-screen listener start and a real local Allow/Deny button for
the pending token. No intent extras, automatic listening, action codec, network owner commands, or
MCP in the APK. Only local loopback with selected disposable identity. Use safe local `adb forward`
for the host official SDK. The fixture owner chooses a new connection and token, toggles each real
machine, revokes one and ends; owner actions come from actual UI, not SDK. Serialize owner toggles
and only permit grant when no local toggle is outstanding. Stop/background revokes all attachments
before socket cleanup. Run on a separate disposable Android 17 ARM64 emulator, not the user's
existing AVD. Verify wrong peer/denial/pending empty/grant/two IDs/gaps/one revocation/fresh session
and actual ordinary release exclusion; no physical phone or iOS/browser generic claim. Reuse the
same Python reader and test disposable credentials, not an Android-specific parser. The existing
JVM witness should remain green after shared-source extraction. Independent security review is
still open; this is a local design and no extra PR until the parent stack can merge.


## Actual Android P0 local witness

A separate default-excluded `:inspector-android-consumer` debug app and ordinary release app
were built with the same two non-Weather Actron machine definitions. Ordinary release has
no developer activity, Internet permission, read listener or registry. The exact local
`verify_protected_android_consumer.py` witness passed on dedicated Android 17 ARM64 AVD
`ActronGenericInspector_20261228` after an initial emulator/ADB process disappearance was
resolved by a foreground run at the recommended port. Actual wrong client and wrong server
identity, local owner UI denial/approval, empty group before grant, two IDs, gap 2..3, revoked
first while second progresses, fresh reattachment and background cut are confirmed by the
official MCP SDK. The normal release was installed on the same test AVD: ordinary first/second
machine UI worked, debug activity and former port did not respond. DEX/manifest/classpath
positive debug/negative release gate passed. No physical device or generic iOS/browser claim.
The test emulator and its isolated AVD files were removed after the process stopped; personal
AVD untouched. Final shared JVM targeted tests, separate JVM SDK, ktlint, dependency graph and
Compose guard passed after shared-source extraction; Android compile/lint and exact release
app witness green. The deliberate release source-set leak built a real mutant APK and DEX gate rejected
`actron.developer.inspector.ProtectedConsumerSession`. Restored Gradle source rebuilt release
successfully and passed the gate; all 116 uncompressed archive entries matched the emulator-tested
release APK (outer signed file SHA differs). Total 11 named local source mutants in this P0 sequence,
plus real stall and early-consent RED cases. No PR or independent review yet.


## 2026-12-29 — generic composition-root ownership and independent review

The earlier two-Store result above is historical. The current checkout-only structural
registry lets the trusted application composition root register selected opaque IDs and
install a structural observer in each actual Store factory, without constructing another
Store or retaining a dispatch capability. The local owner starts the application Stores
and waits for initial committed readiness before selection/grant. A frozen finite selection
of at most eight unique IDs supplies the same protected session/group wire. The registered
group contains two switch instances and a distinct third typed machine executing an actual
locally owned asynchronous command; private model and command payloads never enter the
structural SDK result. A same-single-dispatcher test verifies readiness, command and close
with all three Stores sharing the owner's dispatcher.

The protected JVM process and official SDK passed the real selected mutual TLS scenario:
wrong identities, no data before approval, explicit refusal, fresh consent, unknown ID
rejection, third command transition, bounded gap, per-instance revocation, other instances
remaining live, and close. A deliberate removal of the third observer failed the exact
SDK Loading/ordinal-2 assertion; restoring its source passed again. The current integrated
focused run on the refreshed #310 base passed 21 JVM tests with no skips, both real SDK
witnesses and Detekt. Registry baseline/callback lag, partial rollback/reentry, and session
grant/revoke/close/timeout/interruption failures were independently exercised in earlier
targeted negative witnesses. Existing CI JVM verification now includes the registry,
protected consumer session and actual protected SDK tasks.

The same three-Store application factories were built into actual independent debug and
ordinary non-minified release APKs against unsigned local `1.0.0-beta.4` Maven artifacts
and the BOM. The normal release dependency graph contains only BOM and statechart; the
positive debug graph explicitly selects developer tooling. DEX and manifest checks passed.
The original runtime verifier and exact APKs then passed the full real owner UI/official
SDK scenario on a separate API 36 AOSP ARM64 emulator, including the third command, prior
history gap, one-instance revocation, fresh consent and background cut. The ordinary
release UI executed both switch and third work machine without a developer activity or
listener. Earlier API 37 Google Play image launch attempts were inconclusive and are not
counted. The disposable device was removed; no personal device, physical phone, generic
iOS/browser or cross-device production connection was tested.

Independent Goldfish reviews accepted the registry and lifecycle slices, then the
consolidated source scope, exact baseline/candidate hashes, and preservation of the
current #310 base's Maven byte identity and migration guidance. Two independently
reviewed hardened publication scanner increments were applied with verified baseline
and resulting SHA-256 per file. The 46 scanner tests and 109-coordinate/16-profile
pre-upload verification of previously staged unsigned beta.4 artifacts passed; the
existing Android Maven consumer now exercises graph/DEX/manifest exclusion against its
own freshly staged repository. The mandatory check names and pre-upload staging guard
are unchanged. This design and source consolidation remain local and unmerged, not an
uploaded stable release. Repeat all required checks, artifact staging and consumer
verification for the exact eventual 1.0.0 candidate; no publishing or tag was performed.
