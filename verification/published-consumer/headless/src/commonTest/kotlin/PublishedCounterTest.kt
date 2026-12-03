import actron.test.dispatchAndAwait
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
