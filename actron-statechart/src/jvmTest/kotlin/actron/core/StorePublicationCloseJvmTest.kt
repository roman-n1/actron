@file:OptIn(InternalActronApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StorePublicationCloseJvmTest {
    private data class Counter(
        val count: Int,
    ) : State

    private data object Bump : Action

    private data object Reset : Action

    private class EqualityGate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val armed = AtomicBoolean(true)
    }

    /** Test-only gate in equality: after the original commitStep's last cancellation check. */
    private class GatedCounter(
        val count: Int,
        private val gate: EqualityGate,
    ) : State {
        override fun equals(other: Any?): Boolean {
            if (other !is GatedCounter) return false
            if (count == 0 && other.count == 1 && gate.armed.compareAndSet(true, false)) {
                gate.entered.countDown()
                check(gate.release.await(10, TimeUnit.SECONDS))
            }
            return count == other.count
        }

        override fun hashCode(): Int = count
    }

    @Test
    fun closeWinsAfterTransitionCancellationCheck() =
        runBlocking<Unit> {
            val gate = EqualityGate()
            val saves = AtomicInteger()
            val errors = ConcurrentLinkedQueue<Throwable>()
            val traces = ConcurrentLinkedQueue<StoreTrace<GatedCounter, Bump, Nothing>>()
            val store =
                createRuntimeStore<GatedCounter, Bump, Nothing>(GatedCounter(0, gate)) {
                    stateSaver(StateSaver(save = { saves.incrementAndGet() }, restore = { it }))
                    exceptionHandler(ExceptionHandler { errors += it })
                    probe(StoreProbe { traces += it })
                    state<GatedCounter> {
                        action<Bump> { nextState { GatedCounter(1, gate) } }
                    }
                }
            try {
                store.dispatch(Bump)
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS))
                store.close()
                assertEquals(0, store.currentState.count)
                gate.release.countDown()
                withTimeout(10_000) { store.closeAndJoin() }
                assertEquals(0, store.currentState.count)
                assertEquals(0, store.state.value.count)
                assertEquals(0, saves.get())
                assertTrue(errors.isEmpty())
                assertTrue(traces.filterIsInstance<StoreTrace.StateCommitted<GatedCounter>>().isEmpty())
                val actionInput =
                    traces.filterIsInstance<StoreTrace.InputAccepted<Bump>>().single { it.kind is InputKind.Dispatch }.input
                val finished = traces.filterIsInstance<StoreTrace.ProcessingFinished>().single { it.input == actionInput }
                assertIs<ProcessingOutcome.Cancelled>(finished.outcome)
            } finally {
                gate.release.countDown()
                store.closeAndJoin()
            }
        }

    @Test
    fun sealedPublicationCancelsProcessingBeforeRootCancellation() =
        runTest {
            val traces = mutableListOf<StoreTrace<Counter, Bump, Nothing>>()
            val configuration =
                StoreConfiguration<Counter, Bump, Nothing>(
                    initialState = Counter(0),
                    coroutineContext = EmptyCoroutineContext,
                    settings = emptyList(),
                    plugins = mutableListOf(),
                    probes = mutableListOf(),
                )
            val inputs = StoreInputs<Counter, Bump, Nothing>(hasProbes = { true }, record = { traces += it })
            val execution =
                StoreExecution(
                    context = { EmptyCoroutineContext },
                    contextUsed = {},
                    onFailure = { failure, _ -> throw failure },
                    onClosing = {},
                    onClosed = {},
                )
            val publication =
                StorePublication(
                    configuration = configuration,
                    inputs = inputs,
                    execution = execution,
                    reporting = StoreReporting(configuration),
                    onStatePublished = { _, _ -> error("A rejected commit must not publish") },
                    onEventEmitted = { _, _ -> error("A rejected commit must not emit") },
                )
            val input = inputs.accept(InputKind.Dispatch(Bump))
            // Model a close that has sealed the snapshots but has not yet cancelled the root.
            // Unlike a cancellation exception thrown by application code, this must cancel
            // the active processing Job and produce a Cancelled, not Failed, receipt.
            publication.seal()
            val processing =
                launch {
                    assertFailsWith<CancellationException> {
                        inputs.process(input) { publication.commit(Counter(0), Counter(1)) }
                    }
                }
            processing.join()
            assertTrue(processing.isCancelled)
            assertEquals(Counter(0), publication.currentState)
            assertTrue(traces.filterIsInstance<StoreTrace.StateCommitted<Counter>>().isEmpty())
            val finished = traces.filterIsInstance<StoreTrace.ProcessingFinished>().single()
            assertEquals(input, finished.input)
            assertIs<ProcessingOutcome.Cancelled>(finished.outcome)
            assertEquals(0, inputs.pendingCount)
        }

    @Test
    fun committedSnapshotSurvivesReentrantCloseFromUnconfinedCollector() =
        runBlocking<Unit> {
            val saved = ConcurrentLinkedQueue<Counter>()
            val traces = ConcurrentLinkedQueue<StoreTrace<Counter, Bump, Nothing>>()
            val observed = ConcurrentLinkedQueue<Counter>()
            val closed = CompletableDeferred<Unit>()
            val store =
                createRuntimeStore<Counter, Bump, Nothing>(Counter(0)) {
                    stateSaver(StateSaver(save = { saved += it }, restore = { it }))
                    probe(StoreProbe { traces += it })
                    state<Counter> {
                        action<Bump> { nextState { Counter(1) } }
                    }
                }
            val collector =
                launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    store.state.collect {
                        observed += it
                        if (it.count == 1) {
                            assertEquals(it, store.currentState)
                            store.close()
                            assertEquals(it, store.state.value)
                            closed.complete(Unit)
                        }
                    }
                }
            try {
                store.dispatch(Bump)
                withTimeout(10_000) { closed.await() }
                withTimeout(10_000) { store.closeAndJoin() }
                assertEquals(listOf(Counter(0), Counter(1)), observed.toList())
                assertEquals(listOf(Counter(1)), saved.toList())
                assertEquals(listOf(Counter(1)), store.state.replayCache)
                val commits = traces.filterIsInstance<StoreTrace.StateCommitted<Counter>>()
                assertEquals(1, commits.size)
                assertEquals(Counter(1), store.currentState)
                assertEquals(StoreTrace.StoreClosed, traces.last())
                store.dispatch(Bump)
                assertEquals(Counter(1), store.currentState)
            } finally {
                collector.cancelAndJoin()
                store.closeAndJoin()
            }
        }

    @Test
    fun closeDoesNotWaitForWinningCommitsSaverButJoinDoes() =
        runBlocking<Unit> {
            val saverEntered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val saves = AtomicInteger()
            val store =
                createRuntimeStore<Counter, Bump, Nothing>(Counter(0)) {
                    stateSaver(
                        StateSaver(save = {
                            saverEntered.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                            saves.incrementAndGet()
                        }, restore = { it }),
                    )
                    state<Counter> { action<Bump> { nextState { Counter(1) } } }
                }
            try {
                store.dispatch(Bump)
                assertTrue(saverEntered.await(5, TimeUnit.SECONDS))
                store.close()
                assertEquals(Counter(1), store.state.value)
                assertEquals(0, saves.get())
                val joined = async(start = CoroutineStart.UNDISPATCHED) { store.closeAndJoin() }
                assertFalse(joined.isCompleted)
                release.countDown()
                withTimeout(10_000) { joined.await() }
                assertEquals(1, saves.get())
                assertEquals(Counter(1), store.currentState)
            } finally {
                release.countDown()
                store.closeAndJoin()
            }
        }

    @Test
    fun closeDuringRestorePreservesLazySnapshot() =
        runBlocking<Unit> {
            val restores = AtomicInteger()
            val enters = AtomicInteger()
            val restoreEntered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val store =
                createRuntimeStore<Counter, Bump, Nothing>(Counter(0)) {
                    stateSaver(
                        StateSaver(save = {}, restore = {
                            restores.incrementAndGet()
                            restoreEntered.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                            Counter(7)
                        }),
                    )
                    state<Counter> {
                        enter { enters.incrementAndGet() }
                        action<Bump> { nextState { Counter(8) } }
                    }
                }
            try {
                assertEquals(0, restores.get())
                val reader = async(Dispatchers.Default) { store.currentState }
                assertTrue(restoreEntered.await(5, TimeUnit.SECONDS))
                store.close()
                release.countDown()
                assertEquals(Counter(7), withTimeout(10_000) { reader.await() })
                assertEquals(Counter(7), store.state.value)
                assertEquals(listOf(Counter(7)), store.state.replayCache)
                assertEquals(Counter(7), store.state.first())
                store.dispatch(Bump)
                store.closeAndJoin()
                assertEquals(Counter(7), store.currentState)
                assertEquals(1, restores.get())
                assertEquals(0, enters.get())
            } finally {
                release.countDown()
                store.closeAndJoin()
            }
        }

    @Test
    fun coldCloseDefersRestoreAndConcurrentReadersShareIt() =
        runBlocking<Unit> {
            val restores = AtomicInteger()
            val enters = AtomicInteger()
            val restoreEntered = CountDownLatch(1)
            val secondReaderEntered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val store =
                createRuntimeStore<Counter, Bump, Nothing>(Counter(0)) {
                    stateSaver(
                        StateSaver(save = {}, restore = {
                            restores.incrementAndGet()
                            restoreEntered.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                            Counter(7)
                        }),
                    )
                    state<Counter> { enter { enters.incrementAndGet() } }
                }
            try {
                store.close()
                store.closeAndJoin()
                assertEquals(0, restores.get())
                val first = async(Dispatchers.Default) { store.state.value }
                assertTrue(restoreEntered.await(5, TimeUnit.SECONDS))
                val second =
                    async(Dispatchers.Default) {
                        secondReaderEntered.countDown()
                        store.state.first()
                    }
                assertTrue(secondReaderEntered.await(5, TimeUnit.SECONDS))
                assertFalse(second.isCompleted)
                release.countDown()
                assertEquals(Counter(7), withTimeout(10_000) { first.await() })
                assertEquals(Counter(7), withTimeout(10_000) { second.await() })
                assertEquals(Counter(7), store.currentState)
                assertEquals(listOf(Counter(7)), store.state.replayCache)
                assertEquals(1, restores.get())
                assertEquals(0, enters.get())
            } finally {
                release.countDown()
                store.closeAndJoin()
            }
        }

    @Test
    fun sealedUnreadPublicationRejectsLateWriteAfterRestoring() {
        val restores = AtomicInteger()
        val snapshot =
            StoreSnapshotPublication {
                restores.incrementAndGet()
                Counter(7)
            }
        snapshot.seal()
        assertEquals(0, restores.get())
        assertEquals(Counter(7), snapshot.current)
        assertFalse(snapshot.publish(Counter(8)))
        assertEquals(Counter(7), snapshot.state.value)
        assertEquals(1, restores.get())
    }

    private class EqualityCountingCounter(
        val count: Int,
        private val sameReferenceComparisons: AtomicInteger,
    ) : State {
        override fun equals(other: Any?): Boolean {
            if (this === other) sameReferenceComparisons.incrementAndGet()
            return other is EqualityCountingCounter && count == other.count
        }

        override fun hashCode(): Int = count
    }

    @Test
    fun sealingSameSnapshotDoesNotCallApplicationEqualityOrEmitAgain() =
        runTest {
            val comparisons = AtomicInteger()
            val original = EqualityCountingCounter(0, comparisons)
            val next = EqualityCountingCounter(1, comparisons)
            val snapshot = StoreSnapshotPublication { original }
            val observed = mutableListOf<Int>()
            val collector =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
                    snapshot.state.collect { observed += it.count }
                }
            try {
                assertTrue(snapshot.publish(next))
                runCurrent()
                assertEquals(listOf(0, 1), observed)
                val beforeClose = comparisons.get()
                snapshot.seal()
                runCurrent()
                assertSame(next, snapshot.state.value)
                assertEquals(listOf(0, 1), observed)
                assertEquals(beforeClose, comparisons.get(), "seal must not invoke application equality for the same object")
                assertFalse(snapshot.publish(EqualityCountingCounter(2, comparisons)))
            } finally {
                collector.cancelAndJoin()
            }
        }

    @Test
    fun callerOwnedFlowConflatesEqualSnapshotsAndCloseDoesNotEmit() =
        runTest {
            val store =
                createRuntimeStore<Counter, Action, Nothing>(Counter(0), StandardTestDispatcher(testScheduler)) {
                    state<Counter> {
                        action<Bump> { nextState { Counter(1) } }
                        action<Reset> { nextState { Counter(0) } }
                    }
                }
            val observed = mutableListOf<Counter>()
            val release = CompletableDeferred<Unit>()
            val collector =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
                    store.state.collect {
                        observed += it
                        if (observed.size == 1) release.await()
                    }
                }
            try {
                store.dispatchAndAwaitForTest(Bump)
                assertEquals(Counter(1), store.state.value)
                store.dispatchAndAwaitForTest(Reset)
                assertEquals(Counter(0), store.state.value)
                release.complete(Unit)
                runCurrent()
                assertEquals(listOf(Counter(0)), observed)
                store.dispatchAndAwaitForTest(Bump)
                runCurrent()
                assertEquals(listOf(Counter(0), Counter(1)), observed)
                store.closeAndJoin()
                runCurrent()
                assertEquals(listOf(Counter(0), Counter(1)), observed)
                assertEquals(listOf(Counter(1)), store.state.replayCache)
            } finally {
                release.complete(Unit)
                collector.cancelAndJoin()
                store.closeAndJoin()
            }
        }
}
