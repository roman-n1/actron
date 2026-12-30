# Causal diagnostics

The common API ships with `actron-statechart` and keeps the `actron.diagnostics` package.
Tracing is opt-in: a Store does not collect traces unless the application attaches an observer.

These are KMP diagnostics over actual machine decisions. CausalTraceHub correlates inputs,
committed transitions, commands, timers and cross-Store bridge effects with bounded metadata.
Attach its observer before Store startup and share the hub/unique StoreInstanceIds across a group.
Unknown/evicted provenance is explicitly incomplete; payloads and original exceptions are not retained.

```kotlin
val hub = CausalTraceHub(capacity = 256, sink = applicationDiagnosticSink)
val observer = hub.observer(machine, runtimeStoreId)
val store = MachineStore(machine, context, handler, appScope, observers = listOf(observer))
```

## Correlating application-owned repository work

A command ID is local to one Store. At the application composition root, combine
its explicit `StoreInstanceId` with the actual `CommandEnvelope.id` in your
command handler. Pass that immutable pair to the repository/use case explicitly,
including across `withContext` dispatcher changes. Do not derive correlation from
thread names, timestamps, request contents, or a global current-operation variable.
For this command scope, `CausalTraceHub` already records the registering decision
and its accepted, failed or ignored command inputs with the same pair.

The repository owns its own instrumented operation receipts: e.g. started,
succeeded, cancelled and failed. Keep the receipt metadata bounded and omit
request/response contents, exception messages and credentials. Cancellation is an
observed repository lifecycle outcome, not a fabricated machine transition; the
machine still decides whether a late command result is stale. If the registering
decision has been evicted, report the known trace/parent identity with
`incomplete` when available; do not reconstruct an absent ancestor from time.

The checkout-only JVM witness
`RepositoryCausalWitnessJvmTest` exercises two actual `MachineStore` instances
of one definition and one independently instrumented shared synthetic repository
on a different physical dispatcher. Both first commands have the same local ID;
only the explicit Store identity separates them. It checks cancellation, late
callback rejection, second-Store success, unexpected failure and bounded-history
eviction. This is a demonstrated application-owned pattern, not a new public
repository API or a generic Inspector application-operation protocol.

```sh
./gradlew :actron-statechart:jvmTest --tests '*RepositoryCausalWitnessJvmTest'
```

For a durable workflow, call recordPersisted only after a successful storage commit and supply
the application's input id and any real outbox command provenance. It records committed metadata
as a `TraceAssessment.Receipt`, without re-evaluating guards. Full replay/audit data uses application codecs
and the optional Time Travel module.

SDK bridges are separate optional artifacts: [OpenTelemetry and Sentry](../actron-diagnostics-sdk/README.md)
for JVM and Android, and [Crashlytics](../actron-diagnostics-crashlytics/README.md) for Android. See the
[contract/design guide](../doc/internal/design/2026-10-06-competitive-roadmap.md).

Causal lineage and input provenance use meaningful non-null domain alternatives. Diagnostics
retain only redacted fault metadata, including the old exporter attribute names.
See the [null-free API policy](../doc/guides/absence-policy.md).
