package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.statechart.TransitionKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class ScreenMachineTest {
    private sealed interface State {
        data object Loading : State

        data class Done(
            val result: String,
        ) : State
    }

    private data class Finish(
        val result: String,
    ) : Action

    private sealed interface Output : Event

    @Test
    fun entryDispatchesThroughTheDeclaredGraphAndIsCancelledOnExit() =
        runTest {
            val stopped = CompletableDeferred<Unit>()
            val machine =
                screenMachine<State, Finish, Output>(DefinitionId("screen"), DefinitionVersion("1"), State.Loading) {
                    state<State.Loading> {
                        onEnter {
                            try {
                                dispatch(Finish("result"))
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        }
                        on<Finish> { target { action -> State.Done(action.result) } }
                    }
                    state<State.Done>()
                }
            val store = MachineStore(machine, State.Loading, backgroundScope, coroutineContext = coroutineContext)
            try {
                store.start()
                assertEquals(State.Done("result"), store.state.first { it.context is State.Done }.context)
                stopped.await()
            } finally {
                store.closeAndJoin()
            }
        }

    private sealed interface Search {
        data class Fetching(
            val query: String,
        ) : Search

        data class Found(
            val result: String,
        ) : Search
    }

    @Test
    fun leafTypeIsAvailableInEntryGuardAndTarget() =
        runTest {
            val initial = Search.Fetching("Oslo")
            val machine =
                screenMachine<Search, Finish, Nothing>(DefinitionId("typed-screen"), DefinitionVersion("1"), initial) {
                    state<Search.Fetching> {
                        onEnter { dispatch(Finish(state.query)) }
                        on<Finish> {
                            guard { it.result == state.query }
                            target { Search.Found(state.query.uppercase()) }
                        }
                    }
                    state<Search.Found>()
                }
            val store = MachineStore(machine, initial, backgroundScope, coroutineContext = coroutineContext)
            try {
                store.start()
                assertEquals(Search.Found("OSLO"), store.state.first { it.context is Search.Found }.context)
            } finally {
                store.closeAndJoin()
            }
        }

    private data object Refresh : Action

    private data class Loading(
        val query: String,
    )

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reenterPreservesDataAndRestartsEntryWorkAndTimer() =
        runTest {
            val loading = Loading("Oslo")
            var started = 0
            var stopped = 0
            val machine =
                screenMachine<Loading, Refresh, Nothing>(DefinitionId("refresh"), DefinitionVersion("1"), loading) {
                    state<Loading> {
                        on<Refresh> { reenter() }
                        after(1.seconds) { target { Loading("timer fired") } }
                        onEnter {
                            started++
                            try {
                                awaitCancellation()
                            } finally {
                                stopped++
                            }
                        }
                    }
                }
            val edge = machine.chart.transitions.first()
            assertEquals(edge.source, edge.target)
            assertEquals(TransitionKind.External, edge.kind)

            val store =
                MachineStore(
                    machine,
                    loading,
                    backgroundScope,
                    coroutineContext = coroutineContext,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                )
            try {
                store.start()
                testScheduler.runCurrent()
                testScheduler.advanceTimeBy(600)
                store.dispatch(Refresh)
                testScheduler.runCurrent()
                assertEquals(loading, store.state.value.context)
                assertEquals(2, started)
                assertEquals(1, stopped)

                testScheduler.advanceTimeBy(400)
                testScheduler.runCurrent()
                assertEquals(loading, store.state.value.context)

                testScheduler.advanceTimeBy(600)
                testScheduler.runCurrent()
                assertEquals(Loading("timer fired"), store.state.value.context)
            } finally {
                store.closeAndJoin()
            }
        }

    @Test
    fun reenterCannotBeCombinedWithTarget() {
        assertFailsWith<IllegalArgumentException> {
            screenMachine<Loading, Refresh, Nothing>(DefinitionId("refresh"), DefinitionVersion("1"), Loading("Oslo")) {
                state<Loading> {
                    on<Refresh> {
                        reenter()
                        target { Loading("Rome") }
                    }
                }
            }
        }
    }
}
