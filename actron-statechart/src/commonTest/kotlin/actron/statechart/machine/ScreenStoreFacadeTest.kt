package actron.statechart.machine

import actron.core.Action
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenStoreFacadeTest {
    private sealed interface Phase {
        data class Waiting(
            val query: String,
        ) : Phase

        data class Done(
            val query: String,
        ) : Phase
    }

    private data object Restart : Action

    @Test
    fun directStoreUsesTheSameDefinitionAndActivationOwnedTimer() =
        runTest {
            val initial = Phase.Waiting("Oslo")
            val id = DefinitionId("direct")
            val version = DefinitionVersion("2")
            val closed = CompletableDeferred<Unit>()
            val store =
                MachineStore<Phase, Restart, Nothing>(
                    id = id,
                    version = version,
                    initial = initial,
                    scope = backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                ) {
                    state<Phase.Waiting> {
                        on<Restart> { reenter() }
                        after(350.milliseconds) { target { Phase.Done(state.query) } }
                    }
                    state<Phase.Done> {
                        onEnter {
                            try {
                                awaitCancellation()
                            } finally {
                                closed.complete(Unit)
                            }
                        }
                    }
                }
            try {
                assertEquals(initial, store.currentState.context)
                assertEquals(id, store.currentState.definition)
                assertEquals(version, store.currentState.version)
                assertFalse(store.currentState.isStarted)

                store.start()
                testScheduler.runCurrent()
                testScheduler.advanceTimeBy(300)
                store.dispatch(Restart)
                testScheduler.runCurrent()
                testScheduler.advanceTimeBy(50)
                testScheduler.runCurrent()
                assertEquals(initial, store.currentState.context)
                testScheduler.advanceTimeBy(300)
                testScheduler.runCurrent()
                assertEquals(Phase.Done("Oslo"), store.currentState.context)
                assertFalse(closed.isCompleted)

                store.closeAndJoin()
                closed.await()
                assertIs<Admission.Closed>(store.admit(Restart))
            } finally {
                store.closeAndJoin()
            }
        }
}
