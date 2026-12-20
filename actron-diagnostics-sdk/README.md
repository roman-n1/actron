# actron-diagnostics-sdk

The [common diagnostics API](../actron-statechart/diagnostics.md) is part of `actron-statechart`.

OpenTelemetryDiagnosticSink and SentryDiagnosticSink adapt common CausalTraceEvents on JVM/Android.
Supply an application-owned Tracer or IScopes. The adapters do not initialize SDKs or configure
transports/collection. Metadata-only synthetic failures omit the original exception/payload.
OpenTelemetry receipt spans use explicit parent contexts and are always ended; unavailable parent
contexts are flagged. Sentry uses event-local extras and metadata breadcrumbs.

Use asynchronous SDK exporters for live Store callbacks. Caller owns consent, queues, SDK versions
and lifetime. Firebase is isolated in [actron-diagnostics-crashlytics](../actron-diagnostics-crashlytics).
See the [contract/design guide](../doc/internal/design/2026-10-06-competitive-roadmap.md).

## Remote Inspector boundary

Use OpenTelemetry for **decision metadata** on JVM/Android, not as the Inspector
transport. A receipt span can correlate a Store decision, transition and command
registration. It cannot reconstruct a complete recording, provide iOS support, or
prove that an Inspector received an event. A missing parent context identifies a broken
trace link; it is not a network delivery or loss signal.

Identifiers in metadata can still be sensitive or linkable. Review them before export,
obtain consent, and keep network work off the Store callback using an application-owned
bounded asynchronous exporter. The sink's parent-context capacity does not bound the
exporter's queue. The sink does not configure authentication, retention or shutdown.

Use the [Weather Inspector's separate redacted snapshot](../examples/weather/README.md#local-inspector-handoff)
for read-only graph viewing. Do not send live state or executable checkpoints through spans.
