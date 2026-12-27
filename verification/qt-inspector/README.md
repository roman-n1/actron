# Qt inspector ID boundary (verification only)

The adapter is an optional Linux verification host, not a released Qt inspector.
It translates invokable actions to a supplied private C dispatch function and
publishes a complete Kotlin-owned projection. It does not interpret recording
files, own the selection rules, replay commands, or derive snapshots.

Run `bash verification/qt-inspector/test.sh` with C++17, Qt 5 Core development
headers, `pkg-config`, and `moc`. The test calls the actual QObject meta-method
and reads its properties; the private C dispatch is a test double. It discriminates
adjacent IDs at and above JavaScript's exact integer boundary, rejects a numeric
QVariant, and verifies that selected, live, and preview projections are copied
without changing ID precision.

`test-native.sh` additionally links the actual Kotlin/Native backend from the
shared `HistorySelection` and exercises a portable Weather Retry fixture. It
compiles `InspectorNative.c` as the single raw C-pointer boundary: missing
pointers are rejected or normalized before the non-null Kotlin exports are
called; recording validation and state selection remain Kotlin-owned. The C
boundary contract test uses a stub to verify pointer normalization and callback
context identity. The real backend test verifies malformed recording rejection
and frame selection. With Qt 5 Quick and Test development headers plus the
QtQuick QML module, the same native test also evaluates string versus numeric
frame IDs in a real QML engine and clicks Select, Live and Re-preview in a
QQuickView. The visible ID and snapshot projection must match the canonical
Compose-checked Weather Retry export; a rounded numeric ID must be rejected
without a projection change. This is Linux-host verification of one shared
Kotlin model, not pixel comparison, Aurora/HarmonyOS execution, a separate Qt
product, or a published Qt ABI. The C headers remain private.
