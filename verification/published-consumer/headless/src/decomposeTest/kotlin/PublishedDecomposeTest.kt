import actron.decompose.retainedMachine
import actron.statechart.machine.Admission
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.instancekeeper.InstanceKeeperDispatcher
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PublishedDecomposeTest {
    @Test
    fun retainsMachineAcrossComponentsAndClosesItWithKeeper() =
        runTest {
            val keeper = InstanceKeeperDispatcher()

            fun install() =
                DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                    key = "published-counter",
                    machine = counterMachine,
                    initial = CounterState(),
                    coroutineContext = backgroundScope.coroutineContext,
                )

            val store = install()
            try {
                assertEquals(Admission.Accepted, store.admit(CounterAction.Increment))
                testScheduler.runCurrent()
                assertEquals(1, store.state.value.context.count)
                assertSame(store, install())
                assertEquals(1, store.state.value.context.count)

                keeper.destroy()
                assertEquals(Admission.Closed, store.admit(CounterAction.Increment))
                testScheduler.runCurrent()
                assertEquals(1, store.state.value.context.count)
            } finally {
                store.closeAndJoin()
            }
        }
}
