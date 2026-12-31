# Competitive roadmap execution

Updated: 2026-10-06

## Background

The requested competitive roadmap spans all five waves. PRs #83 and #84 supplied much of
the runtime, replay, durable and verification foundation. This follow-up closes the remaining
capability gaps and ships the first IDE/ecosystem integration, without creating another runtime.

## Policy

| Wave | Capability | Implementation |
| --- | --- | --- |
| 1 | State/transition/timer/guard coverage | Existing real-decision recorder; historyTransitions, errorTransitions and describeGuards |
| 1 | Executable plans for all requested targets | CoverageTarget, CoverageRequirements, targeted generateTestPlan/runPlan; driver extensions |
| 1 | Declared/executable/blocked actions | Existing availableActions with actual typed payloads |
| 1 | whyNot / whyThisTransition | Selection query, observed decision reuse, structural validation and explicit rollback outcome |
| 2 | Invariants, discovery, shrinking, replay | Existing predicates/enforcement, bounded BFS/seeded walks and semantic shrinking; driver.explore and exploreDetailed |
| 2 | Payload domains / constraints | Typed actionGenerator and machine.inputGenerator with timers and external-response inputs |
| 2 | CI diff/coverage/diagrams | Versioned BehaviouralSnapshot, behaviouralReviewArtifacts, executable exporter and PR workflow |
| 2 | Reachability / dead ends | Bounded configuration/history search with explicit incomplete results and terminal-state distinction |
| 3 | Causal trace | New common diagnostic hub: input/root/parent, transitions, commands, timers and cross-Store effects |
| 3 | Replay/versioning/migration/durable/idempotency | Existing codecs, strict definition identities, snapshot/durable migration and atomic outbox contracts; full existing suite retained |
| 3 | Recovery contract | Programmatic recovery reports for authentic executor/durable checkpoints |
| 4 | Compact DSL / typed implementation keys / inspector | Existing nested DSL, GuardKey/EffectKey and interactive Compose inspector |
| 4 | Queries / impact / runtime graph | TransitionQuery, impactTo, active/selected model exports and IDE canvas/source navigation |
| 5 | IntelliJ integration | Installable K2 plugin: Kotlin gutter, version-scoped model references/Find Usages, source-mapped diagram navigation |
| 5 | PR / SDK integrations | Job summary/artifacts; OpenTelemetry and Sentry JVM/Android adapters; isolated Android Crashlytics adapter |

### Coverage and executable discovery

```kotlin
val generator = machine.inputGenerator(
    listOf(actionGenerator<ChatContext, SendMessage>("send") { snapshot, _ ->
        testMessages(snapshot.context).map(::SendMessage)
    }),
    extraInputs = commandAnswers,
)
val target = CoverageTarget.Custom(
    machine.chart.requirements(CoverageTarget.AllTransitions) +
        machine.chart.requirements(CoverageTarget.AllGuardOutcomes),
)
val plan = machine.generateTestPlan(initial, generator, target, maxDepth = 8)
plan.assertReady(requireOptimal = true)
machine.runPlan(initial, plan).assertSuccess()
```

Payload domains and constraints are finite, pure functions of snapshot/time. Blocked actions
remain in the default domain to cover false guards. includeBlocked=false runs an eligibility
query first; actual dispatch then rechecks guards. External responses use actual command ids.
Timer candidates use deterministic deadline/id order and never move logical time backwards.

Cover targets include active states, transitions, guard true/false branches, timer/history paths,
explicit error-state entry paths and custom target states. Error semantics are supplied by the
application; names are not classifiers. History pseudo-nodes are covered through transitions,
never counted as active states. These obligations are finite path/branch coverage, not every
possible combination of failures or histories.

Prefix coverage retains state/guard distinctions even when transition sets match. Exploration
does not merge contexts or histories. exploreDetailed returns the prefix observations without
another decision; original ScenarioCoverage constructors/copy/component ABI is preserved.
Exact bounded set-cover minimizes scenario count in the discovered pool. Missing obligations,
discovery failures and unknown optimality remain explicit. Driver discovery/plan verification
uses independent pure snapshots; a live Store and IO handlers are unaffected.

### Explanations and analysis

whyNot(snapshot, action) checks structural consistency/counters/work without evaluating
invariants, then uses the normal selection query. whyNot(explained) and whyThisTransition reuse
actual observations. An earlier automatic selection remains visible if the same transition's
guard fails on a later microstep: Selected means selected at least once during the attempt;
guard observations retain the later failure and committed=false records the rollback.

Reachability is structural potential, with opaque guards/context/handlers and automatic steps
represented as edges. It is not proof of runtime-stable reachability. Budget exhaustion makes
structurallyUnreachable unknown; unreached remains available. Terminal configurations are
separate from dead ends. Invalid hierarchy is rejected before graph enumeration. Impact is a
conservative metadata/reference set including descendants and transition identities/order.

### CI and IDE artifact contract

BehaviouralSnapshot format 1 exports model ids/kinds/hierarchy, stable trigger keys, guard/effect
labels, timers, transition order, coverage, diagrams and optional source/active/selected data.
Executable rule bodies and payload schemas are opaque. Stable actionKey identities must be
supplied when different typed matchers share names; changing dispatch types behind a stable
key still requires explicit versioning/review. Snapshot format is independent of frozen replay
recording formats, which are unchanged.

behaviouralReviewArtifacts returns behaviour.diff, coverage.diff, before.mmd, after.mmd,
matrix.md and model.actron.json. Coverage regressions and newly uncovered transitions/guard
branches are visible. Model-object property ordering does not create a behavioural change.
The sample exporter asserts actual transition and guard coverage. The workflow reads the
baseline from the PR base Git revision, publishes a summary/files, and fails known structural
changes without a version bump or lost coverage. Absence of a first baseline is explicit.

The committed sample baseline is updated intentionally from the executable exporter:

```shell
./gradlew :behaviour-review:exportBehaviour
cp verification/behaviour-review/build/behaviour-review/model.actron.json .actron/baselines/submission.actron.json
```

Applications register their own machines/export tasks and baseline paths; the library cannot
discover arbitrary definitions hidden in application factories or fabricate payload values.
Repository-relative source maps use positive line numbers and reject traversal/control characters.
IDE navigation additionally checks canonical project containment, including symlinks.

The standalone plugin uses bundled Java/Kotlin/JSON APIs and declares K2 compatibility. Model
references/Find Usages are scoped to one versioned export. Kotlin gutter resolves actual Actron
DSL declarations rather than matching names from unrelated libraries. The canvas renders
text natively; double-click navigates to source or model declaration. It shows at most 200
nodes while retaining the complete transition list. SDK build/PSI tests and installable ZIP
generation run as a separate CI job; installation/publishing remains an explicit user action.

### Production diagnostics and recovery

CausalTraceHub observes actual decisions once and retains bounded metadata. Use one shared
hub and the same unique StoreInstanceIds as MachineGroup for bridge correlation. Store ids
must identify runtime instances, including restarts, rather than logical user/channel ids.
Command/timer outputs link to registration inputs, bridge inputs to effect origins. Unknown
input ids and evicted context are explicit incomplete traces. This memory window is not a
durable audit log or a replacement for application-owned recordings/codecs.

Unexpected command IO failures are retained even when the machine successfully handles its
CommandFailed input. FailureSource distinguishes decision and command failures. recordPersisted
accepts an authentic DurableCommit after successful CAS and explicit application input/command
provenance; selection=null means guard observations are unavailable, never guessed/replayed.
A rejected storage commit supplies no persisted event. Durable handler error reporting and
cross-process audit storage remain application-owned.

The common module retains no action/context/command payloads or original Throwable. SDK adapters
use metadata attributes and sanitized synthetic failures. Callbacks stay short and never call a
Store back; applications choose exporter queues, transports, consent and SDK lifecycle.
OpenTelemetry spans describe receipt of a decision, not command IO duration. Parenting is
explicit, with bounded SpanContext metadata; missing SDK parents are flagged independently.
Sentry and Crashlytics attach report-local keys rather than mutating global custom-key state.

The causal-trace API is embedded in actron-statechart on every core KMP target and remains opt-in;
actron-diagnostics-sdk provides OpenTelemetry/Sentry on JVM and Android;
actron-diagnostics-crashlytics is Android-only and isolates the Firebase dependency. iOS clients
can implement the common DiagnosticSink using their application-owned native SDKs.
BCV supports the common/JVM module APIs; the AGP Android-only Crashlytics target has no BCV
extraction and is checked by host compilation and the SDK contract test.

Recovery reports distinguish cancel-on-exit ordinary work, pending durable idempotent operations
and completed receipts. Ordinary repeat safety is unknown; the application must decide it.
Durable repeat safety assumes the external business idempotency contract. Checkpoints carry
payloads/timer metadata; live events remain ephemeral and persisted mailbox effects are explicit.
Reports inspect authentic validated data; they do not confer persistence or idempotency by themselves.

## Notes

Contract regressions include guard-prefix preservation, explicit error/history targets, timers,
subtype generators, query/impact, incomplete reachability, malformed hierarchy, automatic guard
rollback explanations, codec/diff/source paths, command/bridge causality, handled IO failures,
real durable CAS/outbox provenance, SDK parenting/report isolation and IDE references/navigation.
Final platform/API/CI results are recorded in the MR.

## 2026-12-28 — Agent-native integration and ecosystem ergonomics (planned)

The follow-on is informed by the [Kide 2.5.1 source review](https://github.com/Fuusio/kide/tree/c95f6645461dba5a21df907d5ba61f3c5d3dd17d).
Kide makes a normal application's processors easy for an agent to discover, inspect and drive,
and correlates presentation and domain work. Actron already has a declarative transition model,
bounded causal observations and deterministic replay. The objective is to make these existing
capabilities usable with comparable integration effort, not to adopt another reducer engine.
These are **planned** slices, not delivered or published capabilities. The existing
[tooling status ledger](2026-12-22-tooling-roadmap-status.md) remains the authority for acceptance
evidence; do not duplicate its completed work here.

### Priority and acceptance

| Priority | Deliverable | Acceptance gate |
| --- | --- | --- |
| P0 — developer onboarding | A minimal, opt-in debug-only integration for an application-owned MachineStore registry and the existing protected Inspector; register at the application's composition root, not in every screen. Reuse the read-side MCP adapter and give developers and agents a small setup guide. | A separate consumer with two instances of one definition (not hardcoded Weather) connects to a real running app. Discover distinct stable instance IDs and read actual redacted state, decisions and bounded history. Denial, fresh per-connection consent, revoke, missing history, stale IDs, slow consumer and malformed input are tested. Release artifacts have no debug listener, MCP server or registry. Validate actual Android/JVM first; separately verify iOS and browser adapters using real target runners before claiming those platforms. |
| P1 — end-to-end causal diagnostics | Optional application-boundary hooks connect a machine input through its command to an actual repository/use-case operation, result and next committed decision. Reuse CausalTraceHub / existing diagnostic sinks; support an explicit app-provided correlation handle across coroutine contexts without introducing mandatory domain classes. | Two independent machines call the same repository concurrently; delay/cancel the first and let the second succeed. Distinct causal chains survive a dispatcher switch without global current-context variables or time-based guesses; cancellation, failure, ignored stale results and an evicted or missing ancestor are explicit. No raw query, response, credentials or inferred causality. Prove with an independently instrumented application operation and a named broken-correlation negative test. |
| P2 — controlled agent actions | Add a separate, optional developer action capability to the existing protected session, not a second listener. App registers an allow-listed typed action codec for each eligible instance. Read-only remains the default; the local owner explicitly grants and can revoke write authority. | An SDK client sends an allowed synthetic Retry through an explicitly bounded debug admission path and receives its exact admission and terminal decision receipt (not just an enqueued acknowledgement); a full queue, discarded-on-close, rejected/stale/failed outcomes remain distinct. Wrong instance, unsupported action/payload, revoked grant, replayed request ID and unapproved writes are denied without changing state. Never execute arbitrary external side effects or clear history by default. Separate read/write and test replay scopes; test races between revoke/close and dispatch. |
| P3 — common tooling surface | Add a thin local CLI + agent skill for auditing, explaining and verifying an explicitly selected recording and exporting a reproducible regression. MCP and CLI depend on the same existing validation/report and owner-owned replay registry; no second engine, protocol format or arbitrary path execution exposed to agents. | Both adapters report the same first divergence and exact IDs on the same frozen recording. View-only recordings reject replay/source generation. Source requires an explicit app test oracle; compile the produced test, pass on fixed code and fail on a named mutation. CLI supports stable structured output and meaningful exit codes for CI; SDK configuration is not required for offline CLI use. |
| P4 — Navigation 3 | Optional Compose Navigation 3 hosting adapter that reuses the existing Android saved-state and MachineStore lifetime contracts. Preserve Decompose as an independent alternative; no dependency from core to navigation. | A small independently registered two-destination app navigates, restores arguments/back stack and a machine snapshot after system task recreation, handles a subsequent action, and closes each store exactly once on removal. Test configuration change separately from process recreation and prove ordinary core consumers need no Navigation 3 dependency. |
| P5 — evaluate further adapters | Explore a one-way Jetpack AppState bridge for shared derived values (alpha, Android/JVM only at the reviewed revision). Assess Voyager and Koin ergonomics only against concrete consumer demand; guide/examples before adding modules. | For any bridge, show a real use case and a non-Compose/core-only consumer. The machine is the single writable owner, observation is scoped/cancellable, conflation is explicit for current values and never applied silently to events. No duplicated persistence state or forced alpha/library dependency. Deferred if it adds no measurable value over existing ports. |

Sequence P0 before P2: generic read-only lifecycle and security proof precedes any agent write
access. P1 can reuse the same correlation contract without requiring P2. P3 is an offline
adapter and can progress independently once the shared reader contract is stable. P4 and P5
follow the developer-tooling priority, without displacing already requested multiplatform
verification. Scope each implementation as its own Actron EGM task; design and review
security, ownership, platform/API and persistence contracts before changing behavior.

### P5 assessment — 2026-12-28

Decision: defer new integration modules. This is the documented evaluation outcome, not a
claim that AppState, Voyager or Koin were exercised on every target. The concrete Weather
consumer already derives display values from independent machines (see `CityWeatherComponentStateTest`).
A separate core-only `HostNeutralProjectionTest` verifies two real stores, read-only projections,
conflation of current values but not transient events, independent collector cancellation,
and direct reads without an eager projection job. Run both with:

```sh
./gradlew :actron-statechart:jvmTest --tests '*HostNeutralProjectionTest' \
  :weather:shared:jvmTest --tests '*CityWeatherComponentStateTest'
```

- Jetpack [AppState StateStore](https://developer.android.com/jetpack/androidx/releases/appstate-statestore)
  and [Transform](https://developer.android.com/jetpack/androidx/releases/appstate-transform)
  are still `1.0.0-alpha05`. The published Gradle metadata has expanded beyond the earlier
  Android/JVM review (Android, desktop JVM, iOS ARM64/simulator, JS, Wasm, Linux, macOS ARM64,
  tvOS/watchOS; Transform and StateStore also MinGW x64). Metadata is not a runtime test.
  StateStore's writable state/persistence would introduce another owner for an existing fact;
  Transform could suit app-owned Compose-snapshot calculations, but no concrete Flow-based
  consumer benefit was demonstrated over `projectState`/`combineStates`.
- [Voyager ScreenModel](https://voyager.adriel.cafe/screenmodel/) and
  [restoration](https://voyager.adriel.cafe/state-restoration/) provide lifecycle and navigation
  facilities. An application can use those facilities to own a Store, not to replace its
  state. No concrete consumer justifies a new adapter; require real entry-specific ownership,
  separate snapshot restoration and pop/disposal tests before shipping one.
- [Koin definitions](https://insert-koin.io/docs/reference/koin-core/definitions/) and
  [ViewModel injection](https://insert-koin.io/docs/reference/koin-core/viewmodel/) can construct
  existing application owners; no Actron-specific container is needed. A singleton repository
  is not a singleton Store. Revisit only when a real project demonstrates a measurable benefit.

The [optional host guidance](../../guides/machine-mvi.md#optional-navigation-and-di-hosts)
records ownership boundaries and the evidence required before adopting an integration.
No external dependency, new writable state, runtime API or release target is added.

### P2 checkout-only controlled-action evidence

See [controlled-action verification and scope](2026-12-30-controlled-agent-actions.md).
This is an isolated local JVM synthetic witness and not a new published integration or
mobile/cross-device claim. Existing P1 and P3 ownership and offline replay scopes remain
independent.

### Non-goals and invariant boundaries

- No parallel state runtime, general-purpose Clean Architecture framework, mandatory
  ViewModel, Compose, Navigation, Koin, Repository or UseCase base classes.
- No default unrestricted remote dispatch, global auto-attachment, reflection-based arbitrary
  action injection, default raw state exposure or automatic trust of requested transport
  endpoints. An owner-approved read session is not permission to write.
- No unbounded debug transport/admission buffers or stronger delivery claims than the real contract.
  MachineStore currently defaults to AdmissionPolicy.Unbounded; AdmissionPolicy.Bounded is
  explicit opt-in and reports rejection. Accepted means queued, not decided, and close may
  discard a queued input. Preserve the existing application policy, bounded diagnostic admission,
  explicit acknowledged/retried retained effects, activation and command ownership, revision
  checks, deterministic decisions and replay without live I/O.
- Preserve Total Null Safe, single fact owner, explicit state and lifetime, GRASP/SOLID,
  minimal state space and TDD+M; prove failure modes with named negative/mutation witnesses.
  A prototype, successful compile, optional test or generated source is not proof of
  target runtime, real-app integration, correct behavior or release availability.
- Adopt ideas, not copied implementation. Any future API and platform claims must be
  checked against the exact released module or commit; update the
  [capability map](../../guides/capabilities.md) only as each scope becomes verified.

## Related

- [Derived features](2026-10-06-derived-behavioural-features.md)
- [Gap roadmap](2026-10-06-gap-roadmap.md)
- [Kotlin K2 plugin contract](https://kotlin.github.io/analysis-api/declaring-k2-compatibility.html)
- [OpenTelemetry Java API](https://opentelemetry.io/docs/languages/java/api/)
- [Sentry scopes](https://docs.sentry.io/platforms/java/guides/log4j2/enriching-events/scopes__v7.x)
- [Crashlytics report-local keys](https://firebase.google.com/docs/crashlytics/android/customize-crash-reports)
