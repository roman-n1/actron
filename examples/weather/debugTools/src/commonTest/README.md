# Testing the Weather machines

[Example README](../../../README.md) · [Architecture](../../../docs/architecture.md) ·
[Actron test API](../../../../../actron-test/statechart-testing.md)

All five machines use `screenMachine` with declared transitions and activation-owned entry work.
Tests run the queued Store with injected repositories and virtual time. HTTP decoding
tests use Ktor MockEngine, never the public weather server.

| File | Contract checked |
| --- | --- |
| AdvancedWeatherTestingTest | Finite executor schedules, pending requests, cancellation, restart, city guard |
| CitySearchGraphTest | Exact declared edges, response guard outcomes and remaining deadlines on resume |
| CitySearchScenarioTest | Debounce, success, failure and clearing |
| WeatherScenarioTest | Standalone forecast and advice lifecycles, retry and dismissal |
| GeneratedWeatherScenarios | Recorded executor scenarios with late entry result and late action |
| GeneratedWeatherScenariosTest | Replay without I/O and importable display recordings |
| CitySearchTest | Store/entry/repository integration and cancellation of HTTP |
| WeatherMachinesCoverageTest | Observed state-pair coverage and replacing a query from every phase |
| WeatherHierarchyTest | One parent refresh, three independent children, independent dismissal |
| GeneratedRecordingFilesTest | JVM export of executed scenarios |

## Drive an actual machine

```kotlin
CitySearchMachine.create { emptyList() }.test(scope = this, initial = CitySearchState.Idle()) {
    dispatch(action = CitySearchAction.ChangeQuery(query = "London"))
    expectState<CitySearchState.Debouncing>()
    advanceTimeBy(duration = 350.milliseconds)
    expectState<CitySearchState.Success>()
}
```

`dispatch` settles immediate queued work. `advanceTimeBy` advances coroutine virtual time.
Inject a repository to control the result or await cancellation. The driver
asserts no unexpected failures or pending work and closes its executor. `allowPendingWork` is
only for scenarios intentionally ending during execution.

## Explore delivery schedules

`exploreSchedules` runs a fresh real executor for each bounded prefix. Tests provide finite
choices such as answering the current request, editing the query, advancing time or restarting.
Assertions check the state after each step, and failures retain the actual operation sequence.
This covers entry coroutines and cancellation; a pure static graph explorer cannot execute them.

Weather tests exercise declared edges, accepted and rejected guards, and cancellation on exit.

## Cancellation and late outcomes

Changing query exits the old activation before the new debounce finishes. Repository integration
checks cancellation reaches HTTP. A recorded scenario also feeds an obsolete entry result
through the production decision entrypoint and verifies rejection, then sends an obsolete action
to check revision protection independently. The core DSL tests additionally use a NonCancellable
old entry coroutine to reproduce delivery after exit.

## Record and replay

`GeneratedWeatherScenarios.search(scope = this)` records a concrete executed scenario. Its trace
can be replayed through `Machine.decide` without launching `onEnter`. The display exporter retains
ignored outcomes, context, active nodes and observed transition hits. JVM tests write importable
files under `debugTools/build/generated-scenarios/`.

```sh
./gradlew :weather:shared:jvmTest :weather:debugTools:jvmTest
```


## Reproduce a late result from an executable recording

Run the [recorded City Search regression](kotlin/actron/example/weather/RecordedCitySearchRegressionTest.kt):

```sh
./gradlew :weather:debugTools:jvmTest --tests '*RecordedCitySearchRegressionTest'
```

The example records a controlled broken City Search fixture with real virtual timers. Both
London and Paris reach Loading; the old London result arrives while Paris is still loading.
It decodes the executable recording, verifies the selected prefix on its original machine
and shrinks it while preserving the named stale-result failure and both searches. The same
reduced inputs fail the developer's rule on the broken fixture and pass on the corrected
fixture, even though the corrected behavior no longer matches the original bad trace.
A separate test checks both late and matching replies on the production City Search machine,
without a live Store or a repository call.

### Turn a selected range into Kotlin

Call the [fixture helper](kotlin/actron/example/weather/RecordedSearchRange.kt) from a test
in this module. The input is executable text made by the fixture's typed codec; the
developer supplies both the original definition and a predicate for the failure to keep:

```kotlin
val exported = exportRecordedSearchRange(text, original, from = 4, to = 7, failsAsExpected = ::lateLondonResult)
println(exported.kotlinSource)
```

Positions count the inputs already applied; step 4 is included, step 7 is not.
The exporter verifies steps 0 through the selected endpoint on the original definition
before trusting the cut. In this example checkpoint 4 is at 351 ms with the Paris timer
armed for 701 ms. Shrinking drops the unrelated Retry, not the timer or the late reply.
The [generated Kotlin](kotlin/actron/example/weather/GeneratedRecordedSearchRange.kt)
keeps the setup separate from the minimized suffix. Run it with
`checkRecordedSearchRange(fixed, generatedRecordedSearchRange())`; the developer's
invariant, not the original broken result, is the expectation.

```sh
./gradlew :weather:debugTools:jvmTest --tests '*RecordedSearchRangeTest' --tests '*GeneratedRecordedSearchSourceTest'
```

This worked example accepts the fixture's original start and bounded, command-free input
(Start, TimerFired, ChangeQuery, Retry, Found; whole milliseconds). It refuses unsupported
inputs, versions, ranges and recordings over 256 KiB; the range endpoint is at most 256
and generated source at most 32 KiB. Normal Weather Inspector exports remain display-only.
Use synthetic or explicitly sanitized data: generated Kotlin contains literal payloads.


## Generate the City Search Retry path from the graph

The [bounded Weather example](kotlin/actron/example/weather/CitySearchRetryPath.kt)
selects the version-19 `Error → QueryChanged` transition for `Retry`, not the parallel
`ChangeQuery` transition. The automatic step enters Debouncing, then the separate
350 ms virtual timer enters Loading. The input domain supplies a synthetic, revision-aware
`Failed` action. No repository runs. A matching destination alone is not proof of Retry.

```sh
./gradlew :weather:debugTools:jvmTest --tests '*CitySearchRetryPathTest' --tests '*GeneratedRecordingFilesTest'
```

Import `debugTools/build/generated-scenarios/city-search-retry-path.actron.json` in
Weather Inspector. Its frames highlight the exact transition from its first actual hit.
This file is for viewing, not executable replay; the test re-executes the original typed
inputs without IO. Missing configured failure data, an exhausted decision budget, and no
witness within the configured depth are different outcomes. None proves unreachable.

### Turn the graph witness into a runnable Kotlin test

```sh
./gradlew :weather:debugTools:jvmTest --tests '*GeneratedCitySearchRetryTest' --tests '*GeneratedCitySearchRetrySourceTest'
```

Open `debugTools/build/generated-scenarios/kotlin/GeneratedCitySearchRetry.kt`.
It contains the typed inputs, including the synthetic failure's revision and the two
virtual timer fires. It comes directly from the executed witness, not from Inspector
JSON. The [companion test](kotlin/actron/example/weather/GeneratedCitySearchRetryTest.kt)
replays those compiled inputs without running graph search or a repository to check
the exact version-19 Retry edge and the next 350 ms timer. Replacing Retry with
ChangeQuery still reaches the same final state, but fails the edge assertion.
The recording-range example uses the same input renderer and keeps its output unchanged.

### Export a read-only City Search graph for the IDE

Run this task explicitly from the repository root:

```sh
./gradlew :weather:debugTools:exportCitySearchPreview
```

Open `examples/weather/debugTools/build/city-search-preview/city-search.actron.json` in the
Actron tool window and keep its adjacent `.sources.txt` file. The two
`Error → QueryChanged` arrows (`Retry` and `ChangeQuery`) link to their own
Kotlin declarations. Other transitions stay visible without an inferred source line.
The export does not run the app or the repository. If the code changes, regenerate
the export, let the IDE re-read it, and select **Refresh**.
