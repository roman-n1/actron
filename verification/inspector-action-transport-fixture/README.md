# Local-only protected typed action transport fixture (P2)

**Local synthetic JVM/loopback only; not a normal Actron artifact, published API or cross-device support.**
This isolated candidate adds a separately negotiated v4 action extension to the existing protected
P0 endpoint. The original, independently reviewed V3 local grant/receipt seam is included
unchanged, with its local-only guarantees described below. The new transport contract and actual
SDK verification are specified in the later protected action transport section.

## Source and artifact boundary

The fixture is not in the repository's main Gradle settings. It has no publication plugin, composite
substitution or ordinary Actron Maven dependency. `materialize_runtime.py` selects an explicit full
committed revision, copies the tracked `commonMain` and `jvmAndroidMain` Kotlin sources and strict
policy files to a fresh owner-only directory outside the checkout, and verifies all file identities
before compilation. Default mode still copies unchanged ordinary sources and adds only an inert
marker/local host. `--actions` is an explicit opt-in: **exactly five core** replacements in
`fixtures/overlays` are permitted with both original and replacement SHA-256 pins. No arbitrary
patch, paths, reflection, or caller-provided overlay. A different original core file fails closed,
including the real timeout-fix change since the older receipt prototype. Extra/missing sources,
symlink, drift, shifted source manifest, wrong mode and wrong revision are rejected. The ordinary
source files and ordinary published artifact are not changed.

The independently compiled standalone JVM 11-compatible runtime contains one real `MachineStore`;
the host depends only on that artifact plus ordinary Kotlin dependencies. The release guard compares
the actual normal source archive's five seam files to exact pristine hashes, rejects developer
source/namespace, checks actual binary definitions and references with the existing P0 release
scanner, and exercises disposable injected-leak controls with the **actual same-name** modified
`MachineStoreImpl.class` and ordinary-path modified `MachineStore.kt`. An actual duplicate normal
JAR is rejected both by artifact inventory and the real host entrypoint before dispatch, including
the action witness. Ordinary JAR and source archive hashes must remain unchanged. This is a JVM
fixture-local physical gate; all ordinary publication/Android DEX gates remain independently
required before any future action transport.

## Local action cut and receipt semantics

The fixture only binds a finite typed allow-list to one exact, app-created `MachineStore` with a
real `AdmissionPolicy.Bounded`; unbounded binding is rejected. No extra action queue, invented
per-request SourceId, process-global Store or guessed action identity. The local owner explicitly
creates an opaque generation by `ownerGrant()`. A fast precheck rejects stale/unselected requests
before invoking application code; decoding a bounded payload and stamping the application clock
happen outside the authority gate. The definitive cut rechecks the exact generation, instance and
consecutive finite sequence and reserves the actual queue under the same gate as owner revocation.
Lock order is authority -> queue cut -> tracking only. No callback, suspension, observer, clock,
network operation or deferred completion under the authority gate. Report admission and drive the
real queue outside it. Outstanding tickets and terminal audit ring are finite; sequence high-water
is never reset within a generation, so eviction cannot permit replay. Closing the owner binding is
terminal. In an eventual shared protected connection, revoking write leaves independent approved
read scope where applicable; revoking selected read or connection must synchronously revoke write
before transport cleanup. That transport integration is separate from the inherited local seam; see the protected action transport section below.

The receipt is bound to the exact submission's own completion; no separate ticket parameter can
substitute an unrelated request. The core assigns actual `InputId` at handoff. The seam records
ignored/failed actual decisions and the real `StateCommitted` revision, including a commit followed
by cancelled publication. Pre-handoff discard has explicit Unattributed identity. The receipt
retains only sanitized outcome metadata (no action payload, business state, Throwable or failure
message). A local ticket remains owner-side even after revoke. Nonfatal synchronous application probe
exceptions cannot erase the admission ticket; the first observed terminal outcome is claimed under
the tracking gate, without inventing a failed machine decision or commit. Fatal JVM Errors propagate, even if close throws a nonfatal exception. An already accepted action can
commit after revocation; no rollback or automatic retries. Before-reservation revoke rejects without
changing the queue. Cancellation of a waiter never withdraws the admitted input. Unknown outcomes
must not be treated as committed, discarded or permission to retry; this is not durable business
idempotency or exactly-once across processes.

An action-enabled transport must reuse the same authenticated session endpoint as P0, with
explicit version/capability negotiation and separate exact local write decision, default read-only;
no second listener. It must not hold any session lock across decoder, clock, admission drain or
receipt wait and must prevent peer delivery after revoke, even if a locally accepted action commits.
The inherited V3 local witness alone proves the grant/queue/receipt cut; the separate protected transport witness below tests the local integration.

## Local verification (no external network)

Use the checkout's existing pinned Gradle wrapper, JDK and exact normal runtime/strict-compiler
artifacts built from identical ordinary source trees. For action mode:

```sh
rev=$(git rev-parse HEAD)
fixture=verification/inspector-action-fixture
root=$(python3 "$fixture/materialize_runtime.py" --revision "$rev" --actions)
./gradlew -p "$fixture" --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :host:verifyPackagedRuntime \
  -Pfixture.actions=on -Pfixture.revision="$rev" -Pfixture.sourceRoot="$root" \
  -Pfixture.guardJar=/path/to/verified/nullability-policy.jar \
  -Pfixture.normalRuntimeJar=/path/to/verified/actron-statechart-jvm.jar \
  -Pfixture.normalSourcesJar=/path/to/verified/actron-statechart-jvm-sources.jar
```

The fourteen named actual JVM scenarios cover typed admission, exact committed/ignored/failed outcomes,
bounded queue and outstanding receipt storage, replay/expired grants, wrong instance/invalid and
oversized codec requests, grant revoked while clock or decoder is blocked, concurrent duplicate
sequence, revoked while a real Store callback blocks after reservation, pre-handoff close,
committed-before-publication cancel, cancelled waiter, and close from the actual core acceptance
probe, a throwing acceptance probe with exact conservative InputId attribution, and interleaving
ordinary dispatch with the identical typed singleton, a fresh startup acceptance failure without
a fabricated dispatch identity, and a fatal handoff plus cleanup failure. Artifact controls include duplicate runtime on the real action host, actual same-name seam
class and source injection, exact pristine class byte attestation for every seam class (including
actual same-name Decisions and Submission injections), and original artifact digest preservation. The test program passes only
if every named marker is emitted with exit zero.

Independently verify the reverse runtime path with the normal JAR only, then an intentional duplicate
debug JAR. This is a separate Gradle build with no dependency on the debug fixture; its real JVM
process verifies `CodeSource` for the public Store, Action, chart and implementation, exactly one
matching class resource, absence of developer grant/receipt class resources, and a public counter
action. The duplicate fails before dispatch:

```sh
./gradlew -p "$fixture/ordinary-consumer" --offline --max-workers=2 --no-parallel \
  --no-configuration-cache :verifyOrdinaryConsumer \
  -Pfixture.normalRuntimeJar=/path/to/verified/actron-statechart-jvm.jar \
  -Pfixture.debugRuntimeJar="$fixture/runtime/build/libs/runtime-jvm-0.local.jar" \
  -Pfixture.guardJar=/path/to/verified/nullability-policy.jar
```

Materializer negative controls:

```sh
(cd verification/inspector-action-fixture && python3 -m unittest -v test_materialize_runtime)
```

Seven named behavioral mutation controls use separate temporary fixture directories, invoke the
same packaged host and require its precise failing witness, not a compile/error setup failure:

```sh
python3 "$fixture/verify_mutants.py" \
  --guard-jar /path/to/verified/nullability-policy.jar \
  --normal-runtime /path/to/verified/actron-statechart-jvm.jar \
  --normal-sources /path/to/verified/actron-statechart-jvm-sources.jar
```

Default unchanged source-composition witness remains available by omitting `--actions` and
`-Pfixture.actions=on` (normal source archive not required in that mode). Strict unresolved/inferred
nullable negative control stays a separate `--negative` snapshot with `-Pfixture.negative=on`,
`:runtime:compileKotlinJvm`; it must fail the existing compiler policy at the dedicated synthetic
nullable fixture, not a syntax error or missing dependency.

No ordinary source set, Gradle settings, Maven publishing metadata or production artifact is edited
by this work. Do not copy the overlay into an ordinary `commonMain`, enable a release flag, publish
this artifact, or treat local witness success as permission to expose remote writes.

## Local protected action transport candidate (P0 reuse)

This independent checkout fixture composes the already reviewed local V3 receipt/grant runtime
and eleven exact committed P0 sources. Six P0 replacement files are SHA-pinned against their
ordinary committed inputs; five are copied byte-for-byte. The existing
`ProtectedConsumerSession` owns the **only** loopback TLS listener, and the same
`ProtectedReadStream`/metadata read session handles version negotiation, authenticated local
consent and bounded structural observations. Version 3 keeps the original read-only
behavior and tool list. Version 4 is supported only when an explicit composition-root typed
binding exists. It requires the same read consent first, then a separate exact owner-local
write decision for one selected instance. The peer capability query cannot grant anything.

The transport supports a fixture allow-list of Retry, Ignore and Fail, no arbitrary app
dispatch, class names or raw payloads in the MCP schema. Binary framing uses one operation,
a finite consecutive generation/request sequence, bounded ASCII identifiers and at most
4096 payload bytes; the sample codec rejects any nonempty payload. Unsupported version,
operation, oversized or unsolicited/pipelined input closes or denies the connection. The
read source, vocabulary and client TLS identity loader are the exact existing P0 Python
modules, checked against pinned source hashes before import. The default v3 MCP server is
not modified. V4 is a separately invoked SDK adapter over the same read endpoint.

Owner revocation invalidates the actual V3 grant synchronously before closing read
attachments or transport. Read attachment publication has a revocation tombstone; a
previously captured selection cannot resurrect an instance revoked during acquire. The
P0 attachment revocation hook only performs local metadata invalidation. Connection,
generation, selected instance and sequence identify a receipt; owner-only ledger retains
bounded actual tickets across reconnects (at most 128 pending across eight finite
bindings, 16 terminal). A peer may retrieve only its active generation's receipt. Raw
exception/content never reaches the peer. Unknown is never claimed committed and never permission to retry. Neutral denial only means
no authorized disclosure, not an actual admission rejection. Transport or parse failure is
reported as neutral unknown_delivery, without identity or payload; never retry based on it. Process-fatal errors are intentionally not sanitized into success:
they abort the channel; the transport correlation ledger covers accepted results whose binding
returns nonfatally, while V3 local tickets remain owner-only where the process survives even
if a fatal handoff prevents transport correlation. No durable crash/exactly-once or recovery guarantee is claimed.

Action preparation runs in a bounded one-demand worker outside the read/session/authority
locks. The protected stream checks EOF/unsolicited input while the app decoder or clock
blocks and invalidates authority before attempting interruption. Ordinary local application
actions use the same Store queue. Revocation before reservation prevents admission; after
reservation an actual commit may happen and is retained for the owner, not returned to the
revoked peer. Outbound action reply selection linearizes under the current generation cut,
while actual socket I/O is outside all authority gates. Revocation before selection returns
only a neutral denial. If a reply was already selected and remains in flight, write/read
revocation makes the connection terminal in the same authority cut and aborts it rather than risk a late send. Already transmitted TCP/TLS
bytes physically cannot be recalled. Otherwise revoking write preserves the approved
read connection; revoking one read invalidates its write and leaves unrelated reads.
Explicit owner teardown closes the session and action bindings before registry/Store
teardown. An independently retired P0 capture is observed on the next bounded read poll, not
instantaneously on an unpublished internal capture change. This is checkout-only JVM/localhost synthetic evidence, not an enabled
arbitrary-app integration or cross-device release.

### Additional transport checks

Use the same arguments as the local V3 command, adding the chosen existing official MCP
SDK interpreter:

```sh
./gradlew -p "$fixture" --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :host:verifyPackagedRuntime :host:verifyProtectedActionTransport \
  -Pfixture.actions=on -Pfixture.revision="$rev" -Pfixture.sourceRoot="$root" \
  -Pfixture.guardJar=/path/to/verified/nullability-policy.jar \
  -Pfixture.normalRuntimeJar=/path/to/verified/actron-statechart-jvm.jar \
  -Pfixture.normalSourcesJar=/path/to/verified/actron-statechart-jvm-sources.jar \
  -Pfixture.mcpPython=/path/to/existing/mcp-venv/bin/python
```

The independent actual JVM owner uses ephemeral selected mTLS identities and two actual
Store instances, with ordinary v3 SDK and v4 SDK clients. Checks include exact consent,
unsupported/bounds/typed allow-list refusal, wrong-instance/expired generation/replay/full,
commit revisions/actual InputIds vs ignored, failed and the abrupt frozen Store-close discard fault, blocked real clock and decoder,
accepted-then-revoked owner-only receipt, selected read revocation and publication races,
explicit actual SDK cancellation notification, real EOF, pipelined abort, owner close, owner teardown order and
controlled slow-peer selected-reply abort. Slow-peer evidence is the controlled outbound
selection-before-wire cut, not bandwidth saturation or an internet/network stress test.
No process-global Store, second listener or alternate engine.

The physical release scanner rejects actual transport class bytes under their real or
disguised ordinary archive class paths, in addition to the V3 39 exact pristine seam
class pins and all 34 actual same-name replacements. The source materializer rejects
modified P0 copies. The separate ordinary consumer and normal JAR/source digests
remain unchanged. The SDK and JDK are installed local tools, no network resolution,
publication or tag is used.

Run the additional named transport mutation controls:

```sh
python3 "$fixture/verify_transport_mutants.py" \
  --guard-jar /path/to/verified/nullability-policy.jar \
  --normal-runtime /path/to/verified/actron-statechart-jvm.jar \
  --normal-sources /path/to/verified/actron-statechart-jvm-sources.jar \
  --mcp-python /path/to/existing/mcp-venv/bin/python
```

Each changes only a disposable copy of the isolated fixture and requires the actual
transport witness's named assertion failure, not a compile or setup failure. The
approved immutable local V3 archive remains a separate deliverable. This candidate
requires independent review and explicit new approval before any PR or integration
outside this local synthetic fixture.

V2 adapter controls: four deterministic tests cover close-during-connect, malformed reason/processing JSON, EOF unknown_delivery and neutral denial; mutation controls exercise atomic terminal cut, connection resurrection, and both malformed-response guards. SDK tool cancellation is the official request-ID-matched cancellation notification, not simply cancelling the consumer's local future.

## Developer integration recipe (checkout-only, no public API)

Start by running the exact independent witness from the repository root with JDK 21,
cached Gradle dependencies and an already selected SDK environment:

```sh
scripts/verify_checkout_protected_actions.sh /path/to/actron-mcp-venv/bin/python
# Re-run named local and transport mutation controls:
scripts/verify_checkout_protected_actions.sh /path/to/actron-mcp-venv/bin/python --mutations
```

This wrapper builds the ordinary root JVM JAR and source JAR independently from the
exact committed checkout, then runs the standalone debug runtime and actual official
SDK witness. It checks the static seam class pins, actual injected class rejection,
reverse ordinary runtime code source, exact generated-source inventory and named
adapter tests. It removes its owner-only materialized source directory on exit.

To adapt this pattern in a separately reviewed JVM development application:

1. Keep the ordinary application's release build on its ordinary Maven/BOM runtime.
   Do not add a dependency for P2: no coordinate exists. Use a separate **checkout-only
   JVM debug composition root**, based on this standalone source-composed runtime.
   It is a replacement runtime inside the disposable development host, never alongside
   the ordinary runtime. Do not copy fixture overlays into production source sets.
2. In that debug composition root, register the actual application-owned machine once
   with the existing `StructuralInspectorRegistry.register(instance, machine) { observer -> ... }`.
   Construct its single real Store through the application factory and install the
   structural observer, explicitly choosing `AdmissionPolicy.Bounded` for eligible
   actions. Start and await the Store before freezing its selected structural vocabulary.
   See the `Consumer` in
   [TransportActionWitness.kt](fixtures/src/jvmMain/kotlin/actron/developer/action/TransportActionWitness.kt).
3. In the same explicitly opted-in debug module, bind only reviewed, finite,
   type-safe action codecs to that exact Store instance. The internal debug seam
   `bindDebugActions` and `DebugActionCodec` are fixture source, not a released API.
   Do not provide a generic dispatcher, raw arbitrary JSON, reflection or a codec that
   turns peer input into unapproved external effects. Keep the same Store and queue;
   do not create a second runtime to satisfy the debugger. The synthetic example
   only admits Retry, Ignore and Fail.
4. Instantiate one existing `ProtectedConsumerSession` with the selected local
   mutual TLS identity, structural selection grant, and the optional separate
   `ProtectedActionSession`. The latter uses a finite instance-to-typed-binding map
   and owner-local ledger, not a global Store registry. Owner consent first attaches
   read scope; a **separate local owner decision** calls `ownerGrantWrite(instance)`.
   Only the authorized local composition root may grant/revoke. There is no MCP
   consent or write-grant tool. The original v3 read-only MCP server stays the default.
   For the synthetic v4 host only, the fixture's `action_mcp.py` accepts its exact
   loopback port, structural vocabulary, trust certificate and selected client
   certificate/key at local launch; do not expose those choices to peer tools.
5. The local owner closes/revokes the action session before closing the registry
   or application Store. Do not wait for a later read poll to revoke. An abrupt
   independent Store-close fault is tested separately to distinguish queued discard
   from commit. Neutral denied/unknown_delivery never establishes admission rejection
   or authorizes another action. No automatic retry.

The separate physical boundary still applies to real consumer release builds. Any actual
application adaptation, new typed action set, device/transport or release API requires
a separate acceptance and security review. This recipe demonstrates the synthetic
checkout JVM path; it is not a request to put the fixture in an existing user application.

### Maintain exact source and artifact pins

The core overlay manifest permits exactly five original/replacement source pairs; the P0
manifest permits exactly six copy overlays plus five exact copies. The P0 read adapter
Python manifest also pins the exact protected read modules and their shared SDK-free
display/receipt validators, plus the v3 live socket adapter and verification helpers.
The materializer compares the
committed source bytes at HEAD on every run. The wrapper rejects tracked changes and
untracked authored inputs (including ignored entries) in the protected source roots
before an ordinary build, while allowing only explicit local tool cache/venv and harmless
Finder metadata. The wrapper directs every Python process, including both official SDK
reader subprocesses, to an initially empty private cache directory with bytecode writes
disabled, so a valid-looking pre-existing `.pyc` cannot substitute for pinned source.
Do not update pins merely to make CI green.

If an intentional reviewed change affects a pinned source or the compiler-generated
ordinary seam class bytes, first build and inspect the pristine ordinary root artifact
from the exact new committed source; verify no developer classes or socket/control
references. Then review each affected overlay for semantic parity, update both its
original and replacement SHA explicitly, and re-attest the exact ordinary same-name
class inventory and byte hashes from that independent artifact. The
`ordinary-seam-class-pins.json` is a static reviewed oracle. Never regenerate it in a
test or derive expected bytes from the debug artifact. Repeat strict compiler, actual
host, independent ordinary consumer and actual injected-class negative controls.
An unchanged compiler/source revision that differs on another operating system is a
real reproducibility blocker to investigate, not permission to widen or reset the pin.
