---
name: actron-test
description: Test Actron machines with virtual time, scripted command results, transition coverage and replay regressions. Use when writing or diagnosing tests of Actron behavior, cancellation or restoration.
---

# Test Actron behavior

## Use the right Actron version

- In the Actron checkout, read `actron-test/statechart-testing.md` and check source
  under `actron-test/src/commonMain/`.
- In an app that consumes Actron, resolve its actual version from its dependency
  declaration, version catalog or lockfile. Use the same version's guide in the
  [upstream repository](https://github.com/roman-n1/actron), e.g.
  [beta.4's guide](https://github.com/roman-n1/actron/blob/v1.0.0-beta.4/actron-test/statechart-testing.md).
  Match other examples and API references to that tag; do not assume main matches a
  released dependency. For a composite build, use the included Actron checkout.
  If a matching source or artifact cannot be verified, say what is unknown.
- The driver's scenario syntax varies by version. Verify `MachineTestDriver` and
  `MachineTestDsl.kt` in the matching source before suggesting `machine.test { … }`.
  For a plain Store, prefer the matching `actron-test/README.md` helpers.

## Scenarios

Read the quick start and test-boundary table in `actron-test/statechart-testing.md`
before writing a test. Use Weather's executable `CitySearchScenarioTest` as the first
example: assert no repository call at 349 ms, then the expected call at 350 ms.
Pick the production entry point that can distinguish the failure. A pure
`Machine.decide` test can prove routing, but cannot prove queued execution,
cancellation, or delivery across machines. For a regression, record what assertion
would fail before the fix and verify that failure when reproducible.

Use `runTest` and its scheduler. The machine driver owns a real queued Store, a virtual clock,
and scripted IO. Advance logical time rather than sleeping; feed command results through the
driver instead of mutating context. Match a command explicitly when parallel requests exist.
Do not accidentally complete the first command when the scenario expects a specific region.

Start from a real initial state and reach states through actions/results/timers. Assert the
state and relevant data after each meaningful step. For parallel machines, check that a result,
retry or timeout in one region preserves the other region's state. For separate machines
connected by group routes, exercise the production composition: verify initial fan-out,
refresh routing and independent failures. `WeatherRoutingTest` covers this boundary;
a group route does not imply a single atomic snapshot across machines.

When the scenario DSL is available, use its automatic cleanup and strict pending-work check.
Otherwise wrap `MachineTestDriver` in `try/finally { driver.close() }`, explicitly start it,
settle steps and assert leftover work. Use the driver's advanced API for streamed results,
effects, failures and restoration. Ending with pending work must be an intentional test case.

Select meaningful edge cases from the model: debounce at the boundary, replacement/cancellation,
stale generations or mismatched identities, error/timeout recovery, hierarchy exit, invoke
restart and restoration. For persistence, round-trip the real codec/checkpoint and verify
what re-executes; restoring a request is not resuming arbitrary suspended instructions.
Weather declares debounce with `screenMachine` and `after`. When a checkpoint is restored,
advance virtual time by the remaining delay, not a full debounce interval. Unfinished
`onEnter` work (such as an HTTP read) can restart; do not treat it as a resumed coroutine.
A host may restore navigation alone if the session checkpoint is unavailable. Test
`reenter()`, where available, separately from restore: it cancels the previous entry and
restarts its timer at the full delay without changing state data. See `ScreenMachineTest`.
Test entry outcomes through the queued executor, not `Machine.decide` alone.

## Coverage and reports

For [state-space minimization](../actron-minimize/SKILL.md), check invariants at committed
snapshots and distinguishing continuations through actual inputs, results, restoration, and
entry/exit work. Specify finite abstractions and bounds; a coverage gap is not unreachability.
Preserve genuine independent outcomes and prove old snapshots remain unchanged.

Use the existing `driver.coverage`, `merge`, `assertTransitionsCovered` and `describe` APIs.
Merge only reports from the same definition/version/declaration universe. Exercise reachable
source states rather than manufacturing a green report by inserting transition IDs.
Distinguish transition coverage, state coverage, guard outcomes and input-data coverage.
100% transitions is not exhaustive correctness. Bounded exploration can be incomplete;
report exhausted budgets and missing obligations explicitly.

Weather examples live in `examples/weather/debugTools/src/commonTest/`; if present, read
`CitySearchScenarioTest`, `WeatherScenarioTest` and `WeatherMachinesCoverageTest` for the
current DSL. Do not assume those files exist on an older release.

Run the app's own relevant test task in a consumer checkout. The paths, Weather
example, and Gradle commands below are for the Actron repository, not a consumer app.

Typical focused checks from the Actron repository root:

```sh
./gradlew :weather:debugTools:jvmTest
./gradlew :actron-test:jvmTest
./gradlew :actron-statechart:jvmTest
```

Choose the affected module rather than running all targets blindly. Test UI changes in
`:actron-timetravel-compose:jvmTest`; use actual platform compilation/tests for platform-specific
claims. Inspect XML test reports under `<module>/build/test-results/` on failure. Run formatter
and style checks sequentially. State exactly which commands passed, which failed, and the
measured coverage. Never relabel CI infrastructure failures as passing tests.
