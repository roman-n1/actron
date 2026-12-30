# Read-only MCP developer fixture (checkout only)

This is the first agent-facing slice of the existing Weather Inspector, not a
published Actron artifact or an MCP server running inside an app. It implements
three read-only tools over a **closed synthetic** City Search display receipt.
No production state, network listener, live attachment, command injection, reset,
raw recording import, replay, or automatic grant is exposed.

## Run the actual Store fixture and inspect it

From the repository root, with the project's normal JDK/Gradle prerequisites and Python 3.12:

```sh
./gradlew :weather:debugTools:jvmTest --tests '*WeatherMcpFixtureExportTest' \
  :weather:debugTools:exportWeatherMcpFixture
python3 -m venv /tmp/actron-mcp-venv
/tmp/actron-mcp-venv/bin/python -m pip install -r tooling/actron-mcp/requirements.txt
PYTHONDONTWRITEBYTECODE=1 /tmp/actron-mcp-venv/bin/python -m unittest discover -s tooling/actron-mcp -p 'test_*.py'
/tmp/actron-mcp-venv/bin/python tooling/actron-mcp/verify_fixture.py \
  examples/weather/debugTools/build/weather-mcp-fixture/receipt.json
```

The fixture's owner approves a developer-only `OfflineWeatherViewerRouter`
attachment before the Store starts. The actual Store runs City Search using a
synthetic repository and virtual time. The owner deliberately leaves the latest
snapshot slot unread across more than one commit. The resulting retained Loading
and Success displays pass the existing `WeatherLiveSearchSnapshot` codec's
graph/version/redaction admission, and the receipt includes the observed delivery
ordinals and drained watermark before the attachment is closed. No result or
query string, revision, coordinates, names or raw state enter the receipt.

The JVM exporter is on the test classpath, not the regular Weather debug-tools JAR.
The Python adapter uses the official [MCP Python SDK](https://github.com/modelcontextprotocol/python-sdk)
1.29.0, installed only into the developer host environment. The independent
SDK `ClientSession` verifies stdio negotiation (protocol `2025-11-25`), tool
listing, calls, rejection of unknown actions, retained displays and gaps.
It does not establish support for all protocol revisions or device platforms.

To register the server in a local MCP client, configure an explicit stdio command
with absolute paths to the Python interpreter, `server.py` and the generated
`receipt.json`. A typical client configuration (syntax varies by host):

```json
{
  "mcpServers": {
    "actron-fixture": {
      "command": "/tmp/actron-mcp-venv/bin/python",
      "args": ["/absolute/checkout/tooling/actron-mcp/server.py", "/absolute/checkout/examples/weather/debugTools/build/weather-mcp-fixture/receipt.json"]
    }
  }
}
```

The local path is an explicit startup selection, **not an MCP tool argument**.
The reader rejects oversize, malformed, incompatible, extra-field and non-closed
receipts. Its vocabulary is the one synthetic City Search definition version 19;
there is no arbitrary application recording or redaction implementation here.
The internal fixture receipt is an adapter test artifact, not a new
portable-recording or Inspector wire format. The host cannot create or alter an
Inspector grant. The tool responses are structured MCP results:

| Tool | Meaning |
| --- | --- |
| `actron_list_machines` | One fixture-scoped machine instance; definition and version. |
| `actron_get_state(instance)` | Last *observed* committed display, or explicit `not_observed`. Never a live state. |
| `actron_get_trace(instance, after, limit)` | At most 64 retained frames after the cursor, gaps within the returned interval, next cursor, completion status and drained watermark. |

On the MCP response (not Inspector wire), delivery ordinals, gap boundaries,
watermarks and cursor tokens are canonical decimal strings in the range from 0 to
Kotlin `Long.MAX_VALUE`; pass `next_after` back unchanged. This avoids adjacent
64-bit values collapsing in JavaScript clients. Transition indices remain small
integers. A frame's transition indices come from a single committed decision's canonical
display projection (not cumulative coverage). An ordinal is assigned by the
attachment's bounded observation queue, **not** by the Store. A gap means unseen
observations, not missing or erroneous machine transitions. The reader cannot
recover omitted frames or infer unobserved guards, commands or causes.

Next step: use the same read-side tools on an actual protected live Inspector
session, with explicit fresh local authorization, immutable instance identities,
read-only projection and revocation as the session closes. Do not bypass
redaction, copy raw application state into the host, or allow the MCP tool to
approve itself. A future test-only intent/replay capability must remain explicitly
separate from this read-only surface.

## Live synthetic Store witness (developer host only)

The next slice connects the same three tools to the protected local Inspector
**display v2** protocol, for a single synthetic Store on a POSIX JVM developer host.
Use the same Python environment as above:

```sh
./gradlew :weather:debugTools:verifyWeatherLiveMcpFixture \
  -PactronWeatherMcpPython=/tmp/actron-mcp-venv/bin/python
```

This explicit task owns the disposable Store, mutual-TLS loopback identities and
local owner approval. The Kotlin viewer negotiates the existing protocol and
requires its actual `ATTACHED` response before exposing display metadata. It calls
the existing canonical decoder; a bounded retained view emits only ordinals,
phase, active nodes and transition indices. It pulls at most two frames per host
view; there is no data-plane work in a Store callback beyond the existing projection
and bounded queue. Neither the MCP process nor a tool acquires or approves a grant.

The private host bridge is a Unix-domain socket in a temporary directory owned by
the fixture. On each connection it sends one bounded read-only view and closes;
it never accepts commands or request bodies. The independently launched MCP
stdio server reads the explicitly selected socket afresh for each tool call.
Local owner-coordination signals used by `verify_live.py` are separate test process
pipes, not MCP tools or application transport. A normal app build has no bridge,
MCP server or synthetic owner actions.

The live mode is `live_synthetic`, with `awaiting_owner`, `attached`, or `closed`
status. A pending/closed connection lists no machines; stale state/trace requests
fail without returning the previously observed display. Each attachment gets its
own UUID-scoped instance. Any identity change, invalid frame, decreasing watermark,
transport loss or explicit revocation terminally closes that reader. A new
attachment requires a new owner-approved source and host invocation; no automatic
reconnection or stale capability exists. Calls linearize at their protected viewer
read; a call already admitted before a revocation is not retroactively erased.

Live responses distinguish `known_through` (latest observed ordinal or received
watermark) from `drained_through` (latest actual drain). A trace page's `complete`
means only that the currently known interval was exhausted; it does not mean the
running Store has stopped. The bounded receiver and host retention can omit
observations. Such missing ordinal intervals are reported as gaps, not reconstructed
commits. A real SDK client checks the pending, Idle, Loading (with loss), Success
and revoked states against owner-scripted actual Store operations in the Gradle
task. The independent Python SDK tests also exercise a scripted bridge for
malformed replies, identity changes, disappearing connections and Long precision;
those unit tests alone are **not** a real-Store/live-transport receipt.

## Causal decision diagnosis (closed, CPU-only synthetic witness)

Committed-display history cannot explain ignored inputs. This separate fixture
runs a minimal search statechart through the actual `Machine.decideExplained`
engine and the existing `CausalTraceHub` observer. It does **not** operate the
Weather City Search Store, execute commands or schedule real work. The
test owner supplies the exact timer and command-result inputs to the pure
machine; neither MCP tools nor a remote viewer generate them.

```sh
./gradlew :weather:debugTools:exportMcpCausalDecisionFixture
python tooling/actron-mcp/verify_causal.py examples/weather/debugTools/build/weather-mcp-fixture/causal.json
python tooling/actron-mcp/server.py --causal-fixture examples/weather/debugTools/build/weather-mcp-fixture/causal.json
```

The owner explicitly selects the closed synthetic receipt. It is an allow-listed
subset of `CausalTraceEvent.attributes()` plus the actual candidate dispositions
and guard results, plus the active definition node before the decision. No actions, context, query strings, response bodies, guard
labels, exception messages or unreviewed application metadata leave the fixture.
No inferred guard evaluations or source mapping are presented.

- `actron_list_machines`: exact fixture definition/version/instance.
- `actron_get_decisions(instance, after, limit)`: bounded pages of observed
  decisions, including ignored ones and missing sequence intervals.
- `actron_explain_decision(instance, sequence)`: actual outcome and provenance,
  command/timer ID, parent/root sequence, exact selected transition, candidate
  and observed guard result. Missing ancestors remain explicit even when the
  original observer had retained them. A missing event cannot be explained.

Example: sequence 6 is `ignored:StaleCommand` (command 1, parent 3, root 2
evicted). Sequence 7 is `ignored:NoTransition`, specifically guard rejected at
transition 3; sequence 8 accepts command 2 with the same transition and guard
true. No guard is re-run to answer any query. All IDs/cursors except definition-
scoped transition indices are decimal strings, so adjacent Long values remain
distinct in Web/JS clients.

This is actual engine/observer and MCP stdio evidence; live diagnostics,
admission-rejected input, executor timing, terminal side effects and
cross-machine causal sessions are separate follow-on work, not covered by this
single synthetic machine. The existing display protocol is unchanged.

### Transport-independent attachment boundary (checkout-only prototype)

The host-side `OwnerApprovedMetadataAttachment` is independent of Weather and
sockets. The existing Inspector owner supplies an **already authorized**
read-only poll/release capability and the exact instance, definition/version,
declared node IDs and transition range. It accepts structural metadata only,
copies admitted frames, bounds demand/retention, distinguishes drained from
known observations, and terminally drops history after a closed or invalid
feed. It cannot grant consent, dispatch a machine input or serialize arbitrary
application values.

Weather's protected display-v2 client delegates to this same attachment only
after the provider actually replies `ATTACHED`. The in-process variant uses
the existing Inspector router's exact owner-approved key; it opens no socket.
A new owner-approved attachment invalidates the old one; a pending request
does not. The Weather adapter still requires the canonical redacted display
round-trip before exposing metadata. The MCP Python host remains restricted
to the synthetic Weather schema and does not discover arbitrary applications.

This is deliberately still test-classpath-only. The path to a real application
adapter is to extract the common protected Inspector session contract (the
current remote router and negotiation are developer fixtures), provision an
immutable attachment vocabulary from the app's explicitly permitted machine
definitions, and share that same owner session with local/remote viewer and
MCP consumers. The app supplies sanitized display and causal metadata, and the
owner authorizes the exact instance; the core and regular release binaries
must not acquire an MCP/network dependency. The host can then expand the
strict reader beyond Weather's synthetic vocabulary while retaining bounds,
identity checks and revocation. Verify on an actual installed app with fresh
approval/denial, reconnect, two instances with the same definition, slow-reader
loss, closed/replaced capabilities, malformed frames, and release artifact
exclusion before claiming production support. Do not create a second listener
or permission path solely for MCP.


## Developer bug artifact alongside observation

Use the same `server.py` entrypoint and official SDK. The local developer can
select a typed recording (with its trusted JVM test registry classpath) at
startup, alone or with one existing observation source. Legacy positional
closed-display, `--live-socket` and `--causal-fixture` invocations still work.

```sh
python tooling/actron-mcp/server.py --causal-fixture /owner/causal.json \
  --bug-host-main owner.app.TrustedReplayHost \
  --bug-classpath /owner/developer-test-classpath \
  --bug-artifact /owner/recording.json
```

The JVM fixture uses the generic developer-owned registry in the unpublished
[developer replay toolkit](../../verification/developer-replay/README.md), exact definition/version admission, app-reviewed projections and
actual pure `ReplaySession` verification. It sends a bounded internal report,
not the raw typed artifact. No path, classpath, transport grant or command
is accepted as a tool argument. Candidate checks report match/first divergence
without choosing which application behavior is correct. Recorded steps and
view-only entries are explicitly labeled, and Long times/ordinals use decimal
strings. A `HistoryRecording` selection has display entries and known ordinal
gaps, but no executable replay data; replay is rejected and no source-generation
tool is registered. Source is available only when a specific trusted fixture
oracle provided it. This is checkout-only verification, not general-purpose
production replay admission or automatic generation of correctness assertions.

`./gradlew :developer-replay:verifyGeneratedSyntheticBugRegression --no-configuration-cache
-PactronBugMcpPython=/path/to/venv/bin/python` runs the real Kotlin causal producer
and typed recording exporter. The independent official MCP client calls both
read-sides in one stdio session, verifies view-only denial in a separate
selection, and saves the synthetic oracle source for compiled red/green
verification. See [the fixture guide](../actron-bug-replay-mcp/README.md).

For the reusable owner-run toolkit and actual CurrentWeather host, see [developer replay module](../../verification/developer-replay/README.md).


For a selected developer bug artifact, the owner may optionally specify
`--bug-java /absolute/path/to/jdk/bin/java` at server startup alongside the
trusted host main and classpath. The Weather Gradle verifier uses the exact Java
launcher of its export task rather than relying on a subprocess PATH. It first
checks artifact admission through that host using the official SDK's inherited
environment; then independently opens the MCP stdio session with the same
launcher. A failure reports a fixed diagnostic stage (for example
`host_classpath_or_linkage`, `host_jvm_version`, `host_registry_rejected`,
`host_report_schema`, or `host_nonzero_exit`), not JVM stderr, the selected
path, the classpath or recording contents. The launcher cannot be supplied by
a tool or recording, and the original bare `java` startup remains supported.

### Multi-instance read-side slice (developer tests only)

Before introducing a generic application registry or changing the transport, verify that a finite,
explicitly owner-provided group of already-authorized attachments can expose two independent
instances of the same non-Weather definition. The group is an immutable list (maximum eight),
requires unique instance IDs, has no discovery of unapproved Stores, and delegates read and close
to the existing attachment. Discovery polls each member at most as much as a normal read and is
not a cross-Store atomic snapshot. Revoking one attachment must not revoke the other; no stale
frame after its terminal close. An invalid constructor does not take ownership. No new consent,
network, dispatcher, registry API or production dependency is introduced. The actual Store test
runs two Switch instances and distinguishes their Off/On transitions; a swapped-ID read or a
closed attachment retaining old frames must fail. This is a preparatory P0 test boundary, not the
separate consumer/real protected transport acceptance. Independent review not run for this
checkout-only slice; generic public and transport contracts still require review.

Local ARM64 Mac verification on 2026-12-28: three JVM tests in
OwnerApprovedMetadataGroupTest passed; the deliberately inverted instance match, removed
duplicate check and removed capacity check each failed the corresponding assertion. Restored
source passed, and ktlintCheck and weather:debugTools:detekt passed. Pre-implementation RED
was not run; these are three named source mutations in a test-only fixture, not PIT coverage
of the application or library. No independent review run for this slice.

### Generic metadata group reader: actual non-Weather local fixture

The next opt-in P0 slice reuses the same MCP server tools and recording-page
algorithm. An explicit local owner selects a private read-only Unix snapshot
source and a regular-file structural vocabulary at startup. The vocabulary
contains bounded exact instance IDs, definition/version, node IDs and transition
counts; a vocabulary alone never grants observation. Each received frame must
match an authorized vocabulary and monotone watermarks. Once an observed instance
is removed, it cannot reappear in that reader lifetime; a new owner-approved
session requires a new reader. Invalid input or transport loss closes the group.
No raw state, actions, commands, context, remote grant, or write tool is accepted.
The internal fixture format is not a public recording format or production registry.

```sh
./gradlew :weather:debugTools:verifyMetadataGroupMcpFixture \
  -PactronWeatherMcpPython=/absolute/path/to/venv/bin/python
```

This owner-run fixture uses two actual Switch Stores of one definition. The owner
creates read capabilities after the verifier has seen an empty group, changes
one Store, then closes that attachment and changes the other. The official MCP
SDK uses the original three read-only tools over stdio; the host bridge is the
existing private Unix snapshot socket. The test-specific owner coordination uses
separate process pipes, not MCP tools. This is checkout-only verification, still
not a separate real Android/JVM application or protected network transport for
arbitrary machines. Do not claim P0 completed from this fixture alone.

Local ARM64 Mac: all 25 Python SDK tests passed, including bound-vocabulary and
per-instance revocation cases; the actual JVM Switch group fixture passed
through the existing MCP server and private socket. This proves the fixture
transport/read boundary, not a separately installed application or network grant.
The older protected Weather SDK witness and the new group witness both passed,
as did root ktlintCheck and weather:debugTools:detekt. Four named Python source
mutations (unapproved node, revived ID, decreasing watermark, wrong instance
route) failed the corresponding tests in isolated copies; the original suite
was green. This is selected manual mutation evidence, not JVM PIT coverage.
No pre-implementation RED or fresh independent review was run.

### Separate JVM consumer witness (local developer verification only)

The local console consumer in `verification/developer-replay/src/jvmTest` has
no Weather dependency. Its composition root creates two concrete Stores from
one application-owned definition; both contain a private domain value that is
never serialized into the read wire. The shared `inspectorBridgeTest` sources
are compiled into developer test classpaths only, including the previous
Weather fixture: one group, vocabulary encoder, window and private Unix socket
implementation, rather than a second reader or consent service.

```sh
./gradlew :developer-replay:jvmTest --tests '*LocalInspectorConsumerTest' \
  --tests '*PrivateMcpReadBridgeTest' :developer-replay:verifyLocalInspectorConsumer \
  -PactronWeatherMcpPython=/absolute/path/to/venv/bin/python
```

The app starts before any reader. The test owner, using separate local stdin,
opens a private session, denies it, then opens a new one and grants it. The
observer is disabled before grant or after release; granting a fresh session
seeds the current structural configuration, not old history. The app's
sequential owner commands await actual committed observations before advancing.
The independent SDK verifier checks distinct identities, no read before grant,
explicit skipped intervals, no private label on the raw bounded wire, no write
tool, one-instance revocation while both Stores continue, closing a socket and
fresh consent with no old trace. The verifier also requires that the ordinary
JVM JAR contains no Inspector consumer/bridge classes. The Unix directory is
private to the local OS account; it is **not** per-peer authentication or a
network authorization mechanism. This test is intentionally not an Android,
iOS, browser, device-to-device, or published production integration. P0 still
requires the actual protected Inspector transport and supported app onboarding.

Cloud verification, 2026-12-28: the exact pinned Kotlin compiler compiled the
Actron sources and then the separate consumer against the resulting binary.
Six focused JVM tests (new consumer lifecycle, existing group and window)
passed, and the 25 existing Python SDK tests passed. Two manual Kotlin source
mutations (incorrect ordinal increment, missing release) failed the expected
assertions. The normal Gradle wrapper could not fetch its distribution in this
cloud environment; the standalone compiler was used instead. The full separate
process/socket SDK verifier could not run here: the host denied Unix socket
creation even when the original test was authorized. The required hosted JVM
job must run the full verifier before this witness is accepted. No fresh
independent review, pre-implementation RED, or JVM PIT result is claimed.

The shared private reader refuses a complete snapshot larger than its 64 KiB wire
budget without writing partial bytes or terminating the listener. A later valid
read can still succeed, and a snapshot exactly at the limit is delivered in full.
This remains transport-local refusal, not a claim that arbitrary legal metadata
groups always fit the bounded wire.

Mac regression: the old implementation refused 65,537 bytes but terminated
the worker, so the next valid read timed out. Both boundary tests passed after
the fix. Removing the cap delivered all 65,537 forbidden bytes; replacing
`<=` with `<` discarded a valid 65,536-byte snapshot. Both selected manual
mutations failed the corresponding tests; this is not a JVM PIT result.
