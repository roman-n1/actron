package actron.verification.nativehost

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineStore
import actron.statechart.machine.screenMachine
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName

private sealed interface Phase {
    data object Idle : Phase

    data object Loading : Phase

    data object Done : Phase
}

private sealed interface Input : Action {
    data object Begin : Input

    data object Finish : Input

    data object Publish : Input
}

private data object Finished : Event

// Verification export, not an Actron public ABI or a UI-thread API.
@OptIn(ExperimentalNativeApi::class)
@CName("actron_native_smoke")
fun runNativeHostSmoke(): Int = runNativeHostSmokeWithObserver(useHostDispatcher = false) {}

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@CName("actron_native_smoke_observe")
fun runNativeHostSmokeObserved(observe: CPointer<CFunction<(Int) -> Unit>>): Int =
    runNativeHostSmokeWithObserver(useHostDispatcher = true) { phase -> observe.invoke(phase) }

private fun runNativeHostSmokeWithObserver(
    useHostDispatcher: Boolean,
    observe: (Int) -> Unit,
): Int =
    try {
        runBlocking {
            withTimeout(10_000) {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val machine =
                    screenMachine<Phase, Input, Finished>(DefinitionId("native-host-smoke"), DefinitionVersion("1"), Phase.Idle) {
                        onEvent<Input.Publish> { _, _ -> Finished }
                        state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
                        state<Phase.Loading> {
                            onEnter {
                                try {
                                    started.complete(Unit)
                                    awaitCancellation()
                                } finally {
                                    stopped.complete(Unit)
                                }
                            }
                            on<Input.Finish> { target { Phase.Done } }
                        }
                        state<Phase.Done>()
                    }
                // The observed entry point is called on a dedicated host worker, not the UI.
                // Its runBlocking event loop can own the Store without relying on a vendor
                // default dispatcher; the unobserved C smoke still verifies Dispatchers.Default.
                val owner = this
                val dispatcherContext = if (useHostDispatcher) coroutineContext.minusKey(Job) else Dispatchers.Default
                val store =
                    MachineStore(machine, Phase.Idle, owner, coroutineContext = dispatcherContext) {
                        // A failing Store must fail this fixture, not abort the entire native app
                        // or report a false success. Keep the original Throwable for diagnostics.
                        exceptionHandler(
                            ExceptionHandler { error ->
                                println("Actron native host Store failure: ${error.message}")
                                error.printStackTrace()
                                owner.cancel(CancellationException("Actron native host Store failure"))
                            },
                        )
                    }
                val finished = CompletableDeferred<Finished>()
                val events = store.observeEvent { event -> finished.complete(event) }
                try {
                    store.start()
                    store.state.first { it.isStarted }
                    check(store.currentState.context == Phase.Idle)
                    observe(0)
                    store.dispatch(Input.Begin)
                    check(store.state.first { it.context == Phase.Loading }.context == Phase.Loading)
                    println("Actron native host: Idle -> Loading")
                    observe(1)
                    started.await()
                    store.dispatch(Input.Finish)
                    check(store.state.first { it.context == Phase.Done }.context == Phase.Done)
                    println("Actron native host: Loading -> Done")
                    observe(2)
                    store.dispatch(Input.Publish)
                    finished.await()
                    println("Actron native host: observed Finished")
                    stopped.await()
                } finally {
                    events.close()
                    withContext(NonCancellable) { store.closeAndJoin() }
                }
            }
        }
        0
    } catch (failure: Exception) {
        println("Actron native host smoke failed: ${failure.message}")
        1
    }
