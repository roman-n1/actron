# Synthetic tester-to-agent typed replay witness (checkout only)

This is separate from the live Inspector's read-only display adapter.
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
/tmp/actron-bug-mcp/bin/python -m pip install -r tooling/actron-bug-replay-mcp/requirements.txt
./gradlew :actron-timetravel:jvmTest --tests '*AgentBugRecordingJvmTest'
./gradlew :actron-timetravel:verifyGeneratedSyntheticBugRegression --no-configuration-cache -PactronBugMcpPython=/tmp/actron-bug-mcp/bin/python
```

The Gradle verifier runs the actual Kotlin exporter and independent MCP Python SDK
client. It writes the exact source received from MCP under the module build
directory, compiles it with the repository's pinned Kotlin compiler and resolved
nullability plugin, and runs its JUnit test in two separate JVM processes.
The corrected build must pass; the intentional mutant must fail the exact named
assertion (not merely return a nonzero process status). The negative test is
opt-in verification and does not run as an ordinary JVM unit test. The expected
business rule is explicitly authored for this synthetic app; a difference alone
does not establish which behavior is right. The generated source contains
synthetic typed data only.

The local server command accepts `--classpath` and `--artifact` only at startup,
not via MCP. Tools are read-only:

- `actron_list_bug_sessions()`: selected file's synthetic definition/version,
  capability, and step count; no live app discovery.
- `actron_get_bug_step(session, position)`: zero-based replay-verified before and
  after snapshots, time, input category, and outcome including ignored stale
  answers.
- `actron_verify_bug_replay(session)`: actual startup verification of the buggy
  definition, and first divergence on the corrected definition.
- `actron_get_bug_regression(session)`: generated Kotlin source; does not execute
  the test or write files. The explicit local SDK verifier may save it.

The display-only `HistoryRecording` is never treated as executable. The typed
recording is a different existing Actron format requiring the app's serializers and
matching definition/version. This witness has one allow-listed synthetic machine,
a bounded local file, and no ordinary app dependencies, production data,
real-world IO, remote commands, automatic grants, or general-purpose executable
import. Production integration still requires explicit owner-reviewed artifact
admission, application-owned redaction and serializers, strict depth/resource
limits, and an isolated replay host. Do not copy raw user recordings into a
general-purpose source artifact, or run untrusted source on the user's machine.
