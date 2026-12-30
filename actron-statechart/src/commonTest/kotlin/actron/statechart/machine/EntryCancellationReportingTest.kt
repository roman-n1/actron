package actron.statechart.machine

import actron.core.Action
import actron.core.ExceptionHandler
import actron.core.InternalActronApi
import actron.core.StoreProbe
import actron.core.StoreTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Active entry failures follow the same reporting boundary as active command failures. */
@OptIn(ExperimentalCoroutinesApi::class, InternalActronApi::class)
class EntryCancellationReportingTest {
    private sealed interface Phase {
        data object Working : Phase

        data object Done : Phase
    }

    private data object Finish : Action

    @Test
    fun activeEntryTimeoutReportsOriginalOnce() =
        runTest {
            val seen = mutableListOf<Throwable>()
            val handled = mutableListOf<Throwable>()
            val reported = mutableListOf<StoreTrace.FailureReported>()
            val machine =
                screenMachine<Phase, Finish, Nothing>(DefinitionId("review-entry"), DefinitionVersion("1"), Phase.Working) {
                    state<Phase.Working> {
                        onEnter {
                            try {
                                withTimeout(20.milliseconds) { awaitCancellation() }
                            } catch (e: CancellationException) {
                                seen += e
                                throw e
                            }
                        }
                        on<Finish> { target { Phase.Done } }
                    }
                    state<Phase.Done>()
                }
            val store =
                MachineStore(machine, Phase.Working, backgroundScope, coroutineContext = coroutineContext) {
                    exceptionHandler(ExceptionHandler { handled += it })
                    probe(StoreProbe { if (it is StoreTrace.FailureReported) reported += it })
                }
            try {
                store.start()
                runCurrent()
                advanceTimeBy(19.milliseconds)
                runCurrent()
                assertTrue(handled.isEmpty() && seen.isEmpty() && reported.isEmpty())
                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertEquals(1, seen.size)
                assertEquals(1, handled.size, "active onEnter timeout reaches the handler once")
                assertEquals(1, reported.size, "active onEnter timeout reaches the probe once")
                assertSame(seen.single(), handled.single())
                assertSame(seen.single(), reported.single().error)
            } finally {
                store.closeAndJoin()
            }
        }

    @Test
    fun actualExitCancellationDoesNotReportFailure() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val handled = mutableListOf<Throwable>()
            val reported = mutableListOf<StoreTrace.FailureReported>()
            val machine =
                screenMachine<Phase, Finish, Nothing>(DefinitionId("review-exit"), DefinitionVersion("1"), Phase.Working) {
                    state<Phase.Working> {
                        onEnter {
                            started.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        }
                        on<Finish> { target { Phase.Done } }
                    }
                    state<Phase.Done>()
                }
            val store =
                MachineStore(machine, Phase.Working, backgroundScope, coroutineContext = coroutineContext) {
                    exceptionHandler(ExceptionHandler { handled += it })
                    probe(StoreProbe { if (it is StoreTrace.FailureReported) reported += it })
                }
            try {
                store.start()
                runCurrent()
                assertTrue(started.isCompleted)
                store.dispatch(Finish)
                runCurrent()
                assertIs<Phase.Done>(store.currentState.context)
                assertTrue(stopped.isCompleted)
                assertTrue(handled.isEmpty() && reported.isEmpty())
            } finally {
                store.closeAndJoin()
            }
        }
}
