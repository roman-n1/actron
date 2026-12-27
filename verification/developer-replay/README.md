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
./gradlew :weather:debugTools:exportCurrentWeatherReplay \
  :weather:debugTools:writeCurrentWeatherReplayHostClasspath --no-configuration-cache
python -m venv /tmp/actron-mcp
/tmp/actron-mcp/bin/python -m pip install -r tooling/actron-mcp/requirements.txt
/tmp/actron-mcp/bin/python tooling/actron-mcp/server.py \
  --bug-host-main actron.example.weather.app.debug.WeatherDeveloperReplayHost \
  --bug-classpath "$(cat examples/weather/debugTools/build/weather-mcp-fixture/current-weather-host-classpath.txt)" \
  --bug-artifact examples/weather/debugTools/build/weather-mcp-fixture/current-weather-replay.json
```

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
