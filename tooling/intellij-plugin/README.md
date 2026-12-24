# Actron Behavioural Model — IntelliJ plugin

K2 plugin for IntelliJ IDEA 2025.3+ and compatible Android Studio builds. Uses bundled Java/Kotlin/JSON;
no Kotlin compiler internals. It provides Kotlin DSL state-navigation gutter markers, version-scoped
references/Find Usages in model.actron.json exports, and a native graph with source-map navigation.
Active/selected model data can come from runtime/debug exports; the plugin executes no machine rules.

```shell
../../gradlew -p . buildPlugin test
```

Run from this directory, or `./gradlew -p tooling/intellij-plugin buildPlugin test` from the repository.
The default test SDK is IntelliJ IDEA 2025.3.3. For a local SDK:

```shell
./gradlew -p tooling/intellij-plugin buildPlugin test -Pactron.ide.path='/Applications/Android Studio.app/Contents'
```

ZIPs are under build/distributions. Install one explicitly using the IDE's “Install Plugin from Disk”.
Open a format-1 .actron.json export, select Actron → Refresh, and double-click a node/transition to navigate.
Find usages searches references inside that definition/version. A source map uses repository-relative
paths. Keep the generated `model.actron.json.sources.txt` next to the model export. The plugin checks
that the model and the current Kotlin editor text still match the export before using the stored line.
Legacy exports, unsaved source changes, or invalid locations fall back to the exact model declaration.
The sidecar checks freshness, not authenticity. The canvas shows at most 200 nodes;
the transition list stays complete.

Generate the repository's executable demo with `./gradlew :behaviour-review:exportBehaviour`.
See the [full contract](../../doc/internal/design/2026-10-06-competitive-roadmap.md).

## Preview the Weather City Search machine

1. From the repository root, run `./gradlew :weather:debugTools:exportCitySearchPreview`.
2. Open the Weather example's [CitySearchMachine.kt](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt).
3. Choose the **Actron Split** editor tab and click **Refresh**. The normal
   Kotlin editor is still available; you do not need to wait for indexing to
   open this local preview.
4. In Split, double-click an unambiguous transition. For example, **ChangeQuery**
   and **Retry** leave the same state but point to different Kotlin declarations.
   Move the caret to a uniquely mapped declaration line to highlight its edge in the graph.

This editor doesn't run Gradle or execute machine rules. If the live Kotlin buffer
no longer matches the export, Split stays put rather than jumping to a stale line.
Save the intended changes, regenerate the export and press **Refresh**. This demo
editor is not enabled for arbitrary Kotlin files.

For a measured preview, explicitly rerun the same export with
`-PactronCitySearchPreview=retry`, then click **Refresh**. The small circles mark
the exact arrows taken in the offline Retry run; unmarked arrows are not claims
about reachability. Caret highlighting is independent. A change to the source
or export clears the observation marks. Running the task without the option
writes the ordinary preview without observations.
