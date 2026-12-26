package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class MachineStoreOwnerCancellationJvmTest {
    private data object Ping : Action

    private data object Note : Event

    private val node = StateId("active")
    private val machine =
        Machine<Int, Ping, String, Note>(
            DefinitionId("owner-thread"),
            DefinitionVersion("1"),
            StateChartDefinition(node, listOf(AtomicState(node)), emptyList()),
        ) {
            onAction(node, ActionMatcher.of<Ping>("ping")) { context++ }
        }

    @Test
    fun twoProducerThreadsCannotAdmitAfterTheirDefaultPoolOwnerEnds() =
        runBlocking {
            val owner = SupervisorJob()
            val enteredClock = CountDownLatch(1)
            val releaseClock = CountDownLatch(1)
            val reads = AtomicInteger()
            val clock =
                object : MachineClock {
                    override fun now(): MachineTime {
                        if (reads.incrementAndGet() == 1) {
                            enteredClock.countDown()
                            check(releaseClock.await(10, TimeUnit.SECONDS)) { "test clock gate was not released" }
                        }
                        return MachineTime(Duration.ZERO)
                    }

                    override suspend fun delayUntil(deadline: MachineTime) = error("no timer expected")
                }
            val store = MachineStore(machine, 0, CommandHandler<String, Ping> { _, _ -> error("no command expected") }, CoroutineScope(Dispatchers.Default + owner), clock, Dispatchers.Default)
            val first = CompletableDeferred<Admission>()
            val firstProducer = producer(first) { store.admit(Ping) }
            val second = CompletableDeferred<Admission>()
            val secondProducer = producer(second) { store.feed(SourceId("external"), Ping) }
            firstProducer.start()
            try {
                assertTrue(enteredClock.await(10, TimeUnit.SECONDS))
                owner.cancel()
                withTimeout(10.seconds) { owner.join() }
                secondProducer.start()
                assertEquals(Admission.Closed, withTimeout(10.seconds) { second.await() })
                releaseClock.countDown()
                assertEquals(Admission.Closed, withTimeout(10.seconds) { first.await() })
                assertEquals(1, reads.get())
                assertFalse(store.currentState.isStarted)
            } finally {
                releaseClock.countDown()
                firstProducer.join(10_000)
                secondProducer.join(10_000)
                assertFalse(firstProducer.isAlive)
                assertFalse(secondProducer.isAlive)
                owner.cancel()
                withTimeout(10.seconds) { store.closeAndJoin() }
            }
        }

    private fun producer(
        result: CompletableDeferred<Admission>,
        offer: () -> Admission,
    ): Thread =
        Thread {
            try {
                result.complete(offer())
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }

    @Test
    fun explicitlyClosingOneStoreDoesNotCancelItsSharedOwnerOrSibling() =
        runBlocking {
            val owner = SupervisorJob()
            val shared = CoroutineScope(Dispatchers.Default + owner)
            val handler = CommandHandler<String, Ping> { _, _ -> error("no command expected") }
            val first = MachineStore(machine, 0, handler, shared)
            val sibling = MachineStore(machine, 0, handler, shared)
            try {
                withTimeout(10.seconds) { first.closeAndJoin() }
                assertTrue(owner.isActive)
                assertEquals(Admission.Closed, first.admit(Ping))
                assertEquals(Admission.Accepted, sibling.admit(Ping))
                val committed = withTimeout(10.seconds) { sibling.state.first { it.context == 1 } }
                assertEquals(1, committed.context)
                assertTrue(owner.isActive)
            } finally {
                withTimeout(10.seconds) {
                    first.closeAndJoin()
                    sibling.closeAndJoin()
                    owner.cancel()
                    owner.join()
                }
            }
        }
}
