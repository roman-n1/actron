@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.test.dispatchAndAwait
import actron.test.startAndAwait
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A non-Compose consumer of two real independently owned weather-like machine values. */
class HostNeutralProjectionTest {
    private data class Reading(
        val temperature: Int,
        val revision: Int,
    )

    private data class Display(
        val current: Int,
        val forecast: Int,
    )

    private sealed interface Input : Action {
        data class Updated(
            val reading: Reading,
        ) : Input

        data object Notify : Input
    }

    private data object Notification : Event

    @Test
    fun readOnlyProjectionsConflateValuesButNotEventsAndOwnNoCollectionScope() =
        runTest {
            val machine =
                screenMachine<Reading, Input, Notification>(DefinitionId("weather-value"), DefinitionVersion("1"), Reading(10, 0)) {
                    state<Reading> { on<Input.Updated> { target { it.reading } } }
                    onEvent<Input.Notify> { _, _ -> Notification }
                }
            val current = MachineStore(machine, Reading(10, 0), scope = backgroundScope, coroutineContext = coroutineContext)
            val forecast = MachineStore(machine, Reading(12, 0), scope = backgroundScope, coroutineContext = coroutineContext)
            // Test instrumentation counts calls to the pure projection, so a hidden eager
            // subscription after cancellation would be directly observable.
            var mapped = 0
            val currentValue =
                current.state.projectState { snapshot ->
                    mapped++
                    snapshot.context.temperature
                }
            val forecastValue = forecast.state.projectState { it.context.temperature }
            val summary = combineStates(currentValue, forecastValue, ::Display)
            assertFalse(currentValue is MutableStateFlow<*>)
            assertFalse(summary is MutableStateFlow<*>)
            val direct = mutableListOf<Int>()
            val first = mutableListOf<Display>()
            val second = mutableListOf<Display>()
            val events = mutableListOf<Notification>()
            val observer = current.observeEvent(events::add)
            val directCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { currentValue.collect(direct::add) }
            val firstCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { summary.collect(first::add) }
            val secondCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { summary.collect(second::add) }
            try {
                current.startAndAwait()
                forecast.startAndAwait()
                runCurrent()
                assertEquals(listOf(10), direct)
                assertEquals(listOf(Display(10, 12)), first)
                assertEquals(first, second)
                current.dispatchAndAwait(Input.Updated(Reading(18, 1)))
                runCurrent()
                assertEquals(listOf(10, 18), direct)
                assertEquals(Display(18, 12), summary.value)
                assertEquals(listOf(Display(10, 12), Display(18, 12)), first)
                current.dispatchAndAwait(Input.Updated(Reading(18, 2)))
                runCurrent()
                assertEquals(Reading(18, 2), current.currentState.context)
                assertEquals(listOf(10, 18), direct, "Equal current values are intentionally conflated")
                assertEquals(first, second)
                assertEquals(2, first.size)
                // Identical notifications are not current state and must not be conflated.
                repeat(2) { current.dispatchAndAwait(Input.Notify) }
                runCurrent()
                assertEquals(listOf(Notification, Notification), events)
                assertEquals(2, first.size)

                firstCollector.cancelAndJoin()
                directCollector.cancelAndJoin()
                forecast.dispatchAndAwait(Input.Updated(Reading(20, 1)))
                runCurrent()
                assertEquals(Display(18, 12), first.last())
                assertEquals(Display(18, 20), second.last())
                assertEquals(Display(18, 20), summary.value)
                secondCollector.cancelAndJoin()
                val afterCancellation = mapped
                current.dispatchAndAwait(Input.Updated(Reading(22, 3)))
                runCurrent()
                assertEquals(afterCancellation, mapped, "No hidden eager projection job remains")
                assertEquals(Display(18, 20), second.last())
                assertEquals(Display(22, 20), summary.value, "A direct read derives the latest committed values without a collector")
                assertEquals(listOf(Display(22, 20)), summary.replayCache)
            } finally {
                observer.close()
                directCollector.cancelAndJoin()
                firstCollector.cancelAndJoin()
                secondCollector.cancelAndJoin()
                current.closeAndJoin()
                forecast.closeAndJoin()
            }
        }
}
