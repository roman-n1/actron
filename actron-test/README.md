# actron-test

The Actron test kit includes Store helpers, scripted and generated Machine scenarios,
and export of test traces as view-only recordings.
Await startup/processing, observe states and events, patch configuration before startup,
and inspect which handlers match an action.

For pure Machine commands, clocks and executor checkpoints, use
[Machine testing](statechart-testing.md). For offline test trace inspection, see
[Time Travel export](timetravel-export.md). For checking whether finite configurations
can be combined, use the [finite model audit](finite-model-audit.md) from a checkout.
These APIs share the same test-only dependency.

## Dependency

Follow [installation](../README.md#installation). Add this to the test source set:

```kotlin
commonTest.dependencies {
    implementation(project.dependencies.platform("io.github.roman-n1:actron-bom:$actronVersion"))
    implementation("io.github.roman-n1:actron-test")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
```

## Test the counter

Reuse `counterMachine`, `CounterState` and `CounterAction` from the
[root counter example](../README.md#1-a-store-for-a-counter):

```kotlin
import actron.statechart.machine.MachineStore
import actron.test.dispatchAndAwait
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CounterTest {
    @Test
    fun incrementChangesTheState() = runTest {
        val store = MachineStore(
            machine = counterMachine,
            context = CounterState(),
            scope = this,
            coroutineContext = StandardTestDispatcher(testScheduler),
        )
        try {
            store.dispatchAndAwait(CounterAction.Increment)
            assertEquals(CounterState(1), store.currentState.context)
        } finally {
            store.closeAndJoin()
        }
    }
}
```

`dispatchAndAwait` waits for this input's processing. For a `MachineStore`, `awaitIdle()`
also settles queued inputs and the publication of their decisions. Entry jobs, timers and
commands can still be active. Inspect a checkpoint or use the Machine test driver when the
scenario depends on their completion.

| Helper | Use |
|---|---|
| `startAndAwait()` | Finish startup before assertions or external messages |
| `dispatchAndAwait(action)` | Finish one action's processing |
| `awaitIdle()` / `pendingWork()` | Settle or report queued inputs and decision publication |
| `createRecorder()` | Observe state changes and emitted events from now onward |
| Recorder `receiveEvent` / `assertNoUnconsumedEvents()` | Consume expected effects and detect leftovers |
| `patch { … }` | Change test configuration before startup is requested |
| `diagnoseActionMatches` / `describeHandlers` | Inspect handler matching and declared metadata |

Create the recorder before dispatching events you expect it to capture. Awaiting the Store
from its own handler/observer would deadlock and is rejected. Use the same test scheduler for
decision processing and the Store's owner scope, as in the example.
See [StoreExtensions](src/commonMain/kotlin/actron/test/StoreExtensions.kt),
[StoreRecorder](src/commonMain/kotlin/actron/test/StoreRecorder.kt) and the
[Machine test driver](statechart-testing.md).
