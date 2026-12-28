# Developer-only JVM replay toolkit (unpublished)

This optional module contains the reusable app-owned registry, bounded
file admission and projected report encoder. It is not part of Actron's
BOM, published API, normal core dependency graph or application runtime.
Build from a checkout with `./gradlew :developer-replay:jvmJar`. In this
checkout, a developer host adds `implementation(project(":developer-replay"))`
only in its JVM test/developer source set; the Weather example uses
`debugTools.jvmTest`. A separate developer app can use the locally built
toolkit jar together with the matching Actron time-travel/runtime artifacts
on its own developer classpath; do not attach it to normal production builds.

## Application-owned registration

The application owns the original typed recording export, serializers,
definition revision, approved projection, trusted host and any explicit
correctness oracle. The actual Weather host
`examples/weather/debugTools/src/jvmTest/kotlin/actron/example/weather/app/debug/WeatherDeveloperReplayHost.kt`
registers the existing CurrentWeather v5 definition, not an imitation:

```kotlin
val registration = TypedReplayRegistration(
    ReplayDefinitionKey(machine.id.value, machine.version.value),
    appRecordingCodec,
    listOf(NamedReplayMachine("application", machine)),
    { snapshot -> approvedDisplay(snapshot) },
)
val registry = DeveloperReplayRegistry(listOf(registration), emptyList())
println(inspectDeveloperReplayArtifact(args, registry))
```

The owner explicitly supplies this host's JVM main class and classpath at MCP
startup. The host receives one selected artifact path, imports only registered
format/definition/version identities, executes the pure replay rules, and outputs
a projected JSON report. It must not write arbitrary output or run external
handlers. The file and MCP tools cannot select a class, command or path, and
the adapter never loads code referenced by the artifact. The developer chooses
the trusted executable and app dependencies locally before launch, not through
MCP. No network listener or permission grant is added.

Typed recordings use the existing canonical `RecordingCodec`. For a retained
checkpoint the report labels its origin; it never invents missing history.
Register an explicit `HistoryViewRegistration` for a display-only history
schema: its entries and known gaps remain view-only, and verification/replay
and source generation are denied. A history file is never silently upgraded to
typed data. Project only owner-approved state fields. Mismatch diagnostics
include allow-listed categories from fields actually compared, not raw private
context/effects. Equal projected snapshots can still differ in hidden fields;
`identical_projection` states that fact without revealing either value.

## Run the actual application example

```sh
ACTRON_CHECKOUT="$(pwd -P)"
./gradlew :weather:debugTools:exportCurrentWeatherReplay --rerun \
  :weather:debugTools:writeCurrentWeatherReplayHostClasspath --no-configuration-cache --info
python3 -m venv /tmp/actron-mcp
/tmp/actron-mcp/bin/python -m pip install -r "$ACTRON_CHECKOUT/tooling/actron-mcp/requirements.txt"
# Set this to the absolute Java executable used by the exportCurrentWeatherReplay
# task (the Gradle --info output shows its launched process).
ACTRON_REPLAY_JAVA=/absolute/path/to/jdk/bin/java
/tmp/actron-mcp/bin/python "$ACTRON_CHECKOUT/tooling/actron-mcp/server.py" \
  --bug-java "$ACTRON_REPLAY_JAVA" \
  --bug-host-main actron.example.weather.app.debug.WeatherDeveloperReplayHost \
  --bug-classpath "$(cat "$ACTRON_CHECKOUT/examples/weather/debugTools/build/weather-mcp-fixture/current-weather-host-classpath.txt")" \
  --bug-artifact "$ACTRON_CHECKOUT/examples/weather/debugTools/build/weather-mcp-fixture/current-weather-replay.json"
```

Use absolute paths to the Python interpreter, script, Java executable, classpath
entries and selected artifact in the agent’s MCP configuration, so the launch
does not depend on its working directory. The trusted host computes the replay
report at startup; step and verify tools read that report. After a fix, rebuild
the candidate host/classpath, restart MCP with the same recording, and inspect
the new verification. Run any generated regression separately against the new
build; share generated source only for an approved synthetic fixture with an
explicit oracle. Raw tester captures stay local: Base64 is reversible, not
redaction, and raw application records must never be embedded into source.

The actual CurrentWeather MachineStore runs with synthetic weather data and a
test repository, records its typed steps, and the trusted replay host verifies
them without calling the repository at all. The app projection exposes only
Ready/Loading/Success/Error, never the city's name, coordinates, weather payload
or time. There is no source generation oracle for this app host. The owner
explicitly selects the typed artifact; no automatic raw export is installed.

For verification, `./gradlew :weather:debugTools:verifyCurrentWeatherReplayMcp
--no-configuration-cache -PactronBugMcpPython=/tmp/actron-mcp/bin/python`
uses an independent official MCP client to read the actual app-owned recording.
The synthetic source-generation and causal combined witnesses remain separate
under `./gradlew :developer-replay:verifyGeneratedSyntheticBugRegression`.

This checkout-only tool is not a published compatibility contract or a general
production raw-recording service. Protect the typed file as application data;
redaction applies to the report, not to the underlying artifact.


## Local CLI without MCP

After the same export and trusted host setup above, the standard-library Python
CLI reads the exact same projected replay report as MCP. No MCP SDK or server is
needed. Select only an owner-approved local artifact and trusted app host/classpath:

```sh
python3 -S tooling/actron-mcp/cli.py \
  --java "$ACTRON_REPLAY_JAVA" \
  --host-main actron.example.weather.app.debug.WeatherDeveloperReplayHost \
  --classpath "$(cat "$ACTRON_CHECKOUT/examples/weather/debugTools/build/weather-mcp-fixture/current-weather-host-classpath.txt")" \
  --artifact "$ACTRON_CHECKOUT/examples/weather/debugTools/build/weather-mcp-fixture/current-weather-replay.json" \
  verify
```

Replace `verify` with `list`, `step 0`, or `regression`. Each invocation starts
that explicitly selected trusted host and emits one JSON object. `verify` exits
0 for all matched checks, 1 for an actual divergence, and 2 for rejection or
invalid invocation. Other commands exit 0 on successful reads, 2 on rejection.
Argument syntax errors are reported by argparse on stderr; admitted-operation
errors use a fixed JSON error code, not raw host output. `regression` returns
JSON source only for an explicitly registered app oracle; it never writes or
executes the source. View-only history refuses verification and source. No
live effects, discovery, network listener, or arbitrary artifact-supplied
execution is introduced. Use the same frozen recording and rebuilt trusted
host after a fix; compile and run the approved synthetic generated test separately.

The existing `verifyGeneratedSyntheticBugRegression` and
`verifyCurrentWeatherReplayMcp` witnesses compare CLI and official MCP SDK
results on actual recordings and compile the identical CLI/MCP source on the
corrected and deliberately broken synthetic machine.

For the distinct closed synthetic causal decision receipt, choose `--causal-fixture`
instead of a replay host/artifact and use `list`, `trace`, or `explain`. See the
[causal fixture CLI guide](../../tooling/actron-mcp/README.md#causal-decision-diagnosis-closed-cpu-only-synthetic-witness).
It does not replay inputs or generate source.

## Tester-to-agent handoff from the supported offline desktop demo

```sh
./gradlew :weather:debugTools:runOfflineWeatherInspector
```

Choose **Start QA typed recording**, after the warning that raw synthetic
inputs and states are retained. The normal **Start demo** and the protected
viewer have no typed export control and attach no raw recorder.
The demo retains at most 64 steps. It offers an export only when the initial
snapshot and step zero are still retained, the selection is nonempty, and its
canonical bytes fit within 512 KiB. It refuses to pass a retained suffix off as
a complete prefix. For other registered typed files, `origin` and `step_count`
identify the admitted evidence; a retained checkpoint cannot fill in missing
prior steps.
Run the synthetic search, then choose **Preview typed recording**. The preview
freezes the selected phase, step count and canonical bytes; later responses
cannot change what will be saved. **Cancel typed export** writes nothing.
**Choose local file and save** opens the existing desktop chooser; select the
local destination explicitly. Closing the preview or demo drops the pending
selection. This is synthetic QA data only, no network and no automatic send.
A typed file is not the redacted view-only history: retain it locally and
review it before any intentional handoff.

To inspect the exact selected file, use the same explicit Weather developer
host shown above (it also registers the actual CitySearch v19 definition) and
replace `--bug-artifact` with that absolute local file path. Use a developer
build compatible with the recorded definition and version; the QA verifier
uses the exact Java launcher of its UI test task. The app projection reports
only the phase, not the raw query or result. No repository execution or source
generation oracle is available for this definition.

`./gradlew :weather:debugTools:verifyQaTypedExportMcp --no-configuration-cache
-PactronBugMcpPython=/tmp/actron-mcp/bin/python` clicks the actual desktop QA
UI in a Compose test with a test-controlled local file selection. It previews
Loading, completes the response to Success, then confirms and verifies the
exact selected Loading file through the app-owned MCP host. The verifier uses
the UI test task's exact Java launcher and performs a privacy-safe startup
preflight under the SDK's inherited environment before opening the stdio session. The ordinary and
protected viewers do not gain any typed export controls. The direct headless
acceptance reuses the same Store and selection controller; it does not claim
to exercise the native dialog.
