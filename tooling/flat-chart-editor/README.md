# Flat chart sketch

An optional local desktop editor for starting a **new flat Actron statechart**. It is not
an IDE plugin or part of any published runtime artifact. It does not open, parse or run
Kotlin or Gradle.

## Run (JDK 21+, a desktop session)

From the repository root:

```sh
classes=$(mktemp -d)
javac --release 21 -encoding UTF-8 -d "$classes" tooling/flat-chart-editor/src/*.java
java -cp "$classes" actron.flat.editor.FlatChartEditor
rm -rf "$classes"
```

Add states, select the initial state, and create action-triggered transitions. The diagram
and read-only Kotlin preview reflect the same draft. The diagram draws a route once per
ordered pair, including self-loops. Select a numbered transition in the list to see its
route highlighted; actions sharing the same route remain separate rows and separate Kotlin
transitions. Renaming a state retargets its incoming and outgoing edges; deleting one
removes its edges, and if it was initial, the first remaining state becomes initial.

Select **Save new .kt…** to export exactly the previewed text. Cancelling writes nothing.
Connect every state from the initial state before exporting. The editor refuses to overwrite an existing file. Move the generated declarations into
your own source package and use the normal Actron APIs to supply behavior and runtime.
Kotlin is the source of truth after export: there is no import or two-way editing.

The sketch supports up to 12 atomic states and 48 transitions. Names use ASCII letters,
digits and underscores, beginning with a letter. One state has at most one transition
per action. Reusing an action across different states and self-loops are supported.
Guards, effects, timers, eventless transitions, nested/parallel/final states and release
UI assembly are deliberately not exposed.

## Verify

```sh
bash tooling/flat-chart-editor/test.sh
```

The test checks the exact generated Kotlin, edit/validation semantics, a headless diagram
render and no-overwrite export. Optionally pass a path to a fresh `.kt` fixture to keep
the generated Kotlin for an ordinary Actron compilation. It is not a GUI click test.
