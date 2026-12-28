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


## Optional Android Navigation 3 host

[Navigation 3](https://developer.android.com/guide/navigation/navigation-3/save-state)
can host the existing `savedScreenStore`; Actron does not own the back stack.
Use an immutable `@Serializable` `NavKey` with a stable unique **instance ID**
and immutable destination arguments. Two copies of the same destination must
have different content keys, even when their arguments match. Allocate each ID
at navigation, never at recomposition. Let Navigation 3 restore the keys and
let Actron restore each machine snapshot separately.

Use both entry decorators, in this order, and create the ViewModel in the
entry scope using its `SavedStateHandle`. The existing `savedScreenStore` owns
closure/restore; do not close a retained Store just because the entry temporarily
leaves composition. Popping an entry clears only that entry's owner.

```kotlin
@Serializable
data class SearchKey(val instance: String, val query: String) : NavKey

@Composable
fun SearchNavigation() {
    val backStack = rememberNavBackStack(SearchKey("first", "Tokyo"))
    NavDisplay(
        backStack = backStack,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<SearchKey>(clazzContentKey = { it.instance }) { key ->
                val model = viewModel<SearchViewModel> {
                    SearchViewModel(createSavedStateHandle(), key.query)
                }
                SearchScreen(model.store)
            }
        },
    )
}
```

This abbreviated consumer sketch uses the app's `SearchViewModel` constructor
and `SearchScreen`. The actual compiled, test-only checkout witness uses the
first stable Navigation 3 (1.0.0) and lifecycle decorator 2.10.0; it is not a
new Actron navigation dependency or a claim about all versions. Its two real
entry-owned Stores are tested in `Navigation3SavedScreenTest`: normal Activity
recreation retains owners; a separate marshalled Bundle recreation creates new
owners, which is not an OS process-death test. On a disposable emulator the
external UI witness kills the *background* test process with `am kill`, checks
new PID/same system task, both restored arguments and edited machine states, and
an accepted action in the restored active node.

```sh
./gradlew :actron-compose:connectedAndroidDeviceTest
# Only on an explicitly disposable emulator; the following resets the test APK.
adb -s emulator-5554 install -t -r actron-compose/build/outputs/apk/androidTest/actron-compose-androidTest.apk
python3 scripts/verify-navigation3-process.py --serial emulator-5554 --output actron-compose/build/reports/navigation3-process
```

No dependency on Navigation 3 is added to the published Actron core, Compose,
or persistence runtime. Decompose remains an independently supported host.
