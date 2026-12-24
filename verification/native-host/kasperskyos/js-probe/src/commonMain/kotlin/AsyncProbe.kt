import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineStore
import actron.statechart.machine.screenMachine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

// The host supplies real monotonic time and cancellable JS timers, not a TestScope.
internal fun launchAsyncProbe() {
    CoroutineScope(Dispatchers.Default).launch {
        withTimeout(8_000) {
            runStoreProbe(cancelEarly = false, deadline = 200.milliseconds)
            runStoreProbe(cancelEarly = true, deadline = 1_000.milliseconds)
        }
    }
}

private suspend fun CoroutineScope.runStoreProbe(
    cancelEarly: Boolean,
    deadline: Duration,
) {
    val entered = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val emitted = CompletableDeferred<Unit>()
    var events = 0
    val machine =
        screenMachine<Phase, Input, Finished>(DefinitionId("kasperskyos-js-store"), DefinitionVersion("1"), Phase.Idle) {
            onEvent<Input.Report> { _, _ -> Finished }
            state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
            state<Phase.Loading> {
                onEnter {
                    try {
                        entered.complete(Unit)
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
                after(deadline) { target { Phase.Done } }
            }
            state<Phase.Done> { onEnter { dispatch(Input.Report) } }
        }
    val store = MachineStore(machine, Phase.Idle, this, coroutineContext = Dispatchers.Default)
    val observer =
        store.observeEvent {
            check(it == Finished)
            events++
            emitted.complete(Unit)
        }
    try {
        store.start()
        store.state.first { it.isStarted }
        check(store.currentState.context == Phase.Idle)
        val beforeBegin = TimeSource.Monotonic.markNow()
        store.dispatch(Input.Begin)
        store.state.first { it.context == Phase.Loading }
        entered.await()
        if (cancelEarly) {
            check(events == 0)
            store.closeAndJoin()
            stopped.await()
            check(store.currentState.context == Phase.Loading)
            // Wait past the original real deadline, not merely for the state change.
            delay(deadline + 100.milliseconds)
            check(store.currentState.context == Phase.Loading)
            check(events == 0)
        } else {
            store.state.first { it.context == Phase.Done }
            emitted.await()
            stopped.await()
            check(beforeBegin.elapsedNow() >= deadline)
            check(events == 1)
        }
    } finally {
        observer.close()
        withContext(NonCancellable) { store.closeAndJoin() }
    }
    if (cancelEarly) {
        println("ACTRON KOS JS STORE CANCELED before deadline; no Done or Finished; entry stopped")
    } else {
        check(events == 1)
        println("ACTRON KOS JS STORE Idle -> Loading -> Done; real timer; one Finished; entry stopped")
    }
}
