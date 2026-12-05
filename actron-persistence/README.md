# actron-persistence

Production checkpoint serialization and restoration for Actron machines and invocations.
The common API depends on `actron-statechart` and serialization. It has no Compose UI,
recorder, event buffer, inspector, file recorder or replay executor.

Use `machinePersistence`, `invocationPersistence` and `checkpointGroup` to persist the
current executor state without adding a debug history dependency. Saving a checkpoint
does not start recording or retain previous checkpoints.

The existing `Recording`, `RecordedStep`, `RecordingCodec` and wire migrations live here
as shared data/serialization primitives. A checkpoint uses the same frozen representation
as a recording with no steps. These types retain their `actron.timetravel` package for
source and JVM class-name compatibility; their presence does not enable history recording.
`actron-timetravel` re-exports this artifact, so existing debug integrations keep their imports.
The JSON formats and their versions are unchanged.

Internally, `RecordingCodec` owns format selection and the public error contract.
`RecordingWireEncoder` owns canonical ordering; `RecordingWireReader` owns conversion
and validation of wire values. The wire schema and built-in migrations are kept separately.
Part decoders preserve their existing exception messages and omit internal causes;
the two corresponding Detekt baseline entries retain that compatibility contract.

`MachinePersistence` and `InvocationPersistence` capture live executors and create unstarted
stores for resumption. Their internal checkpoint codecs own serialization, definition/version
compatibility and resumability validation. The invocation codec composes the parent and child
machine codecs directly. Saving validates the composition before encoding child and parent.
Restoring checks document identity first, decodes child then parent, and validates the
reconstructed composition. Validation and application-serializer call order are preserved.

Checkpoint groups freeze their registrations when built. A binding validates saved values
and prepares a frame update; all bindings must succeed before `initial` or any frame writer
is called. Valid updates are applied in registration order. This prevents invalid saved data
from partially updating the host frame; it does not roll back a failing host writer.

For recording and replay, add [actron-timetravel](../actron-timetravel/README.md) only to the
build that needs debugging. For an application with separate debug and release wiring, see
[Weather](../examples/weather/README.md#debug-and-release-initialization).


## Android saved state without Decompose

Declare the immutable screen state with `@Serializable` (or supply a custom
`KSerializer`). Use the Android-only adapter once per stable key in a Jetpack
ViewModel that receives a `SavedStateHandle`. The adapter finds the generated
serializer; the overload with `stateSerializer` accepts a custom one:

```kotlin
import actron.persistence.android.savedScreenStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

class SearchViewModel(handle: SavedStateHandle) : ViewModel() {
    val store = savedScreenStore(
        savedStateHandle = handle,
        key = "search",
        machine = searchMachine,
        initial = SearchState.Idle,
    )
}
```

Actron registers the saved-state provider, reads the last committed screen when
Android saves its Bundle, and restores its state and active node before starting
the new Store. Actron also closes the Store with the ViewModel. The actions and
one-time effects do not need serializers and are not restored.

This covers a system-recreated task after process death, not a new task after
force-stop or task removal. Keep state small: a payload over 32 Ki characters is
not written; an incompatible or missing snapshot starts from the initial state.
Unfinished entry work can restart. Put data that must survive independently of
the task in persistent storage.
