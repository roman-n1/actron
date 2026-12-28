@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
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
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class OfflineWeatherViewerReconnectTest {
    @Test
    fun incompatibleViewerCannotReplaceTheCurrentViewerOrRestartTheRunningStore() =
        runTest {
            val response = CompletableDeferred<List<CityOption>>()
            val router = OfflineWeatherViewerRouter()
            val requestedQueries = mutableListOf<String>()
            val observer =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) = router.observe(decision.snapshot.context.offlinePhase())
                }
            val store =
                MachineStore(
                    CitySearchMachine.create { query ->
                        requestedQueries += query
                        response.await()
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
                val a = router.approveCompatibleViewer()
                router.present(router.poll(a))
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), router.status(a))

                store.dispatch(CitySearchAction.ChangeQuery("  Synthetic private input  "))
                runCurrent()
                advanceTimeBy(349.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Debouncing>(store.state.value.context)
                assertEquals(emptyList(), requestedQueries)
                val held = router.poll(a)
                assertEquals(OfflineSearchPhase.Debouncing, assertIs<OfflineObservationPoll.Ready>(held.update).observation.phase)
                router.detach(a)
                assertEquals(OfflineObservationViewStatus.Disconnected, router.status(a))

                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Loading>(store.state.value.context)
                assertEquals(listOf("Synthetic private input"), requestedQueries)
                val b = router.approveCompatibleViewer()
                router.present(router.poll(b))
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 0), router.status(b))

                assertEquals(
                    OfflineViewerRequestResult.UnsupportedVersion,
                    router.requestAttach(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION + 1),
                )

                // The old delivery was polled before detach but arrives after the new baseline.
                router.present(held)
                router.detach(a)
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 0), router.status(b))

                response.complete(emptyList())
                runCurrent()
                assertIs<CitySearchState.Success>(store.state.value.context)
                router.present(router.poll(b))
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 0), router.status(b))
                assertEquals(listOf("Synthetic private input"), requestedQueries)
            } finally {
                router.close()
                store.closeAndJoin()
            }
            assertEquals(
                OfflineViewerRequestResult.Closed,
                router.requestAttach(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION),
            )
        }
}

private fun OfflineWeatherViewerRouter.approveCompatibleViewer(): OfflineViewerAttachment {
    val request = assertIs<OfflineViewerRequestResult.Pending>(requestAttach(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION))
    return assertIs<OfflineViewerAttachResult.Attached>(allow(request.request)).key
}
