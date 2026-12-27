package actron.example.weather

import actron.core.InputAttribution
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherLiveSearchSnapshot
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WeatherLiveSearchSnapshotTest {
    @Test
    fun committedSuccessCarriesOnlyAllowlistedDisplayAndRealGraph() =
        runTest {
            val query = "PRIVATE-LIVE-QUERY"
            val option = CityOption(City("PRIVATE-LIVE-CITY", 61.123456, -73.654321), "PRIVATE-LIVE-REGION")
            val reply = CompletableDeferred<List<CityOption>>()
            val requests = mutableListOf<String>()
            val committed = CompletableDeferred<Decision<CitySearchState, Unit, CitySearchEvent>>()
            val observer =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) {
                        if (decision.snapshot.context is CitySearchState.Success) committed.complete(decision)
                    }
                }
            val store =
                MachineStore(
                    CitySearchMachine.create { value ->
                        requests += value
                        reply.await()
                    },
                    CitySearchState.Idle(),
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                    observers = listOf(observer),
                )
            try {
                store.start()
                runCurrent()
                store.dispatch(CitySearchAction.ChangeQuery(query))
                runCurrent()
                advanceTimeBy(350.milliseconds)
                runCurrent()
                reply.complete(listOf(option))
                runCurrent()

                assertTrue(committed.isCompleted)
                val decision = committed.await()
                val raw = assertIs<CitySearchState.Success>(decision.snapshot.context)
                assertEquals(query, raw.query)
                assertTrue(raw.revision > 0)
                assertEquals(listOf(option), raw.results)
                assertEquals(listOf(query), requests)

                val frame = WeatherLiveSearchSnapshot.capture(decision)
                val bytes = WeatherLiveSearchSnapshot.encode(frame)
                val received = WeatherLiveSearchSnapshot.decode(bytes)
                assertEquals(WeatherDisplay.Search(CitySearchState.Success("", 0, emptyList())), received.screen)
                assertEquals(listOf("Success"), received.active)
                assertEquals(mapOf(6 to 1L), received.hits)
                assertEquals(frame, received)
                assertEquals(raw, store.state.value.context)
                for (marker in listOf(query, option.city.name, option.region, "61.123456", "-73.654321")) {
                    assertFalse(marker in bytes.decodeToString())
                }

                val unsafe = frame.copy(screen = WeatherDisplay.Search(raw))
                assertFailsWith<IllegalArgumentException> { WeatherLiveSearchSnapshot.encode(unsafe) }
                val recording = WeatherRecording.import(bytes)
                val unredacted = recording.copy(entries = listOf(recording.entries.single().copy(snapshot = unsafe)))
                assertFailsWith<IllegalArgumentException> { WeatherLiveSearchSnapshot.decode(WeatherRecording.codec.encode(unredacted)) }
                assertFailsWith<IllegalArgumentException> { WeatherLiveSearchSnapshot.decode(ByteArray(WeatherLiveSearchSnapshot.MAX_BYTES + 1)) }
            } finally {
                store.closeAndJoin()
            }
        }
}
