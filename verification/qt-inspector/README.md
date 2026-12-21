# Qt inspector ID boundary (verification only)

The adapter is an optional Linux QtCore test host, not a released Qt inspector.
It translates invokable actions to a supplied private C dispatch function and
publishes a complete Kotlin-owned projection. It does not interpret recording
files, own the selection rules, replay commands, or derive snapshots.

Run `bash verification/qt-inspector/test.sh` with C++17, Qt 5 Core development
headers, `pkg-config`, and `moc`. The test calls the actual QObject meta-method
and reads its properties; the private C dispatch is a test double. It discriminates
adjacent IDs at and above JavaScript's exact integer boundary, rejects a numeric
QVariant, and verifies that selected, live, and preview projections are copied
without changing ID precision.

Next: bind this dispatch to Kotlin `HistorySelection`; then use the portable
Weather Retry fixture from the existing JVM scenario exporter to exercise the
real backend from Qt. This test does not run QML, Kotlin/Native, or the Aurora or
HarmonyOS SDKs. The C header is private to verification and is not published.
