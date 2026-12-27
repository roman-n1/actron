# Synthetic tester-to-agent typed replay witness (checkout only)

This test-only witness uses the single read-only adapter in `tooling/actron-mcp/server.py`.
A real synthetic search Store runs under a virtual clock with a deterministic
command double. It intentionally discards a good result, then exports the existing
canonical typed Recording format. A developer explicitly selects that local file
and the application-specific JVM test classpath before starting the MCP process.
The host imports only a bounded typed file, checks exact machine definition and
version via `ReplaySession`, re-decides all recorded inputs, and compares an explicit
corrected rule. It executes no command handlers during replay. The SDK server
exposes only the test host's immutable results.

With Gradle prerequisites and Python 3.12:

```sh
python3 -m venv /tmp/actron-bug-mcp
/tmp/actron-bug-mcp/bin/python -m pip install -r tooling/actron-mcp/requirements.txt
./gradlew :developer-replay:jvmTest --tests '*AgentBugRecordingJvmTest'
./gradlew :developer-replay:verifyGeneratedSyntheticBugRegression --no-configuration-cache -PactronBugMcpPython=/tmp/actron-bug-mcp/bin/python
```

The Gradle verifier runs the actual Kotlin exporter and independent MCP Python SDK
client. The same stdio session reads independently produced causal evidence and
actual typed bug replay; a separate view-only history selection proves replay is denied. It writes the exact source received from MCP under the module build
directory, compiles it with the repository's pinned Kotlin compiler and resolved
nullability plugin, and runs its JUnit test in two separate JVM processes.
The corrected build must pass; the intentional mutant must fail the exact named
assertion (not merely return a nonzero process status). The negative test is
opt-in verification and does not run as an ordinary JVM unit test. The expected
business rule is explicitly authored for this synthetic app; a difference alone
does not establish which behavior is right. The generated source contains
synthetic typed data only.

The unified server command accepts `--bug-host-main`, `--bug-classpath` and `--bug-artifact` only at startup,
not via MCP. Tools are read-only:

- `actron_list_bug_sessions()`: selected file's synthetic definition/version,
  capability, and step count; no live app discovery.
- `actron_get_bug_step(session, position)`: zero-based recorded before and after snapshots, time, input category and
  outcome including ignored stale answers, or a separately labeled view-only
  display entry. Consult candidate checks before claiming a replay match.
- `actron_verify_bug_replay(session)`: actual startup verification of registered
  candidates and their first divergences; never available for view-only history.
- `actron_get_bug_regression(session)`: generated Kotlin source, available only when an explicit
  fixture oracle provided it; does not execute the test or write files. The explicit local SDK verifier may save it.

The display-only `HistoryRecording` is never treated as executable. The typed
recording is a different existing Actron format requiring the app's serializers and
matching definition/version. This witness has one allow-listed synthetic machine,
a bounded local file, and no ordinary app dependencies, production data,
real-world IO, remote commands, automatic grants, or general-purpose executable
import. Production integration still requires explicit owner-reviewed artifact
admission, application-owned redaction and serializers, strict depth/resource
limits, and an isolated replay host. Do not copy raw user recordings into a
general-purpose source artifact, or run untrusted source on the user's machine.

## Developer-owned registry boundary

`DeveloperReplayRegistry` is an unpublished optional JVM developer module, not a second
production server or published API. It is the shared admission/inspection
component now used by the synthetic MCP host. Register one explicit typed
`RecordingCodec` and trusted pure `Machine` candidates for each exact
definition/version key, and a separate application-owned display projection.
Multiple unrelated schemas can coexist; the file cannot select a class,
serializer or executable beyond these registered identities. Candidate labels
are local developer choices. Divergence is evidence of changed behavior, not a
claim that either candidate is correct.

The registry accepts only an owner-selected regular local file, bounds bytes,
JSON nesting, declared entries and projection size, and requires the canonical
encoding of the existing codec. Decoder errors and raw replay mismatch strings
are not transported: reports contain only projected snapshots, input categories,
time, recorded outcome, and the first actual mismatch per registered candidate.
An application must provide an approved projection; arbitrary user data is not
automatically sanitized by Actron. A host-local typed callback is available to
the trusted registration owner (the synthetic fixture uses it to generate source
from the same admitted file, never from a second read).

Register a `HistoryRecordingCodec` separately to open its display-only schema.
It returns known ordinal gaps but never inputs or executable checks. The typed
recording can start from a retained checkpoint; the report marks that origin and
does not invent the omitted prefix. Neither typed replay nor history import can
prove the original exporter captured every omitted input or a trailing gap.
No command handlers, external IO, live Store, remote actions, runtime plugin
loading, or raw artifact transfer are exposed by this registry.

The independent registry tests use two unrelated machine definitions (integer
counter and private-string latch) and confirm exact version binding, first actual
divergence, projection redaction even on mismatch, retained checkpoints, known
history gaps, malformed/unknown/oversized rejection and projection limits.

For the reusable owner-run toolkit and actual CurrentWeather host, see [developer replay module](../../verification/developer-replay/README.md).
