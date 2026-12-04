import actron.logging.Logger
import actron.logging.LoggerJournalSink
import actron.logging.simpleLogging
import actron.observability.RecordingSession
import actron.observability.StoreInstanceId
import actron.statechart.machine.MachineStore
import actron.statechart.recordTo
import actron.test.dispatchAndAwait
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublishedCounterTest {
    @Test
    fun dispatchesThroughPublishedMachineStore() =
        runTest {
            val store = counterStore(backgroundScope)
            try {
                store.dispatchAndAwait(CounterAction.Increment)
                assertEquals(1, store.state.value.context.count)
            } finally {
                store.closeAndJoin()
            }
        }

    @Test
    fun dispatchesAndLogsThroughPublishedMachineStore() =
        runTest {
            val storeLogs = mutableListOf<String>()
            val journalLogs = mutableListOf<String>()
            val journal = RecordingSession(backgroundScope, sinks = listOf(LoggerJournalSink(logger = Logger { _, _, message -> journalLogs += message() })))
            val store =
                MachineStore(counterMachine, CounterState(), backgroundScope, coroutineContext = backgroundScope.coroutineContext) {
                    plugin(simpleLogging(logger = Logger { _, _, message -> storeLogs += message() }))
                    recordTo(journal, StoreInstanceId("published-counter"))
                }
            try {
                store.dispatchAndAwait(CounterAction.Increment)
                assertEquals(1, store.state.value.context.count)
            } finally {
                store.closeAndJoin()
                journal.close()
            }
            assertTrue("Action: Increment" in storeLogs)
            assertTrue(journalLogs.any { "StateCommitted" in it })
        }
}
