@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package consumer

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublishedSmokeTest {
    @Test
    fun publishedMachinesDeliverEventsThroughAnExplicitRoute() =
        runTest {
            System.getProperty("consumer.expected.java.feature")?.let {
                assertEquals(it.toInt(), Runtime.version().feature(), "CI must execute the smoke on the requested Java runtime")
            }
            val (counter, receiver) = connectedCounters(this)
            try {
                listOf(counter, receiver).forEach { it.start() }
                runCurrent()
                assertEquals(0, receiver.currentState.context.count)
                counter.dispatch(Increment)
                runCurrent()
                assertEquals(1, counter.currentState.context.count)
                assertEquals(1, receiver.currentState.context.count, "the declared route delivered the action")
                val pending = receiver.pendingEffects.pending.single()
                assertEquals(Ev, pending.event)
                assertTrue(receiver.pendingEffects.acknowledge(pending.id))
                assertTrue(receiver.pendingEffects.pending.isEmpty())
            } finally {
                listOf(counter, receiver).forEach { it.close() }
            }
        }
}
