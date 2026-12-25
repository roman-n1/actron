# Aurora Compose smoke with Actron

This opt-in experiment builds the same Actron state machine used in the native
host fixture and displays its callbacks in the vendor Compose UI. It is not a
production Aurora target, API, or publication.

The official Compose sample's older Kotlin runtime and the native Actron
runtime are built separately. The Aurora toolchain links the real Actron
archive into a private shared library with two C exports and hidden Kotlin
symbols. The UI loads that RPM-private library, starts work on a C worker,
and renders its ordered phase and completion notifications on the Compose
owner. No production Gradle toolchain changes or fallback state simulation.

The GitHub workflow builds x86_64 and aarch64 separately on Docker-enabled Linux.
It first runs the queue contract with a deliberate C test double, then builds
the real Kotlin/Native fixture from the pinned Actron revision and stages the
matching bridge into the RPM. It requires the bridge path to be present in
the signed RPM. The fixture's source, SDK and architecture are in the artifact
provenance file. No production signing credential is used.

To verify on a matching Aurora target, install the signed RPM with Aurora
ADT and start `io.github.romann1.ActronComposeSmoke`. Select **Run** twice;
each run must display its own `Idle → Loading → Done` and **Actron verified**.
The completed counter must advance to 2. A built RPM or Linux-only smoke is
not evidence that the Aurora target actually ran.
