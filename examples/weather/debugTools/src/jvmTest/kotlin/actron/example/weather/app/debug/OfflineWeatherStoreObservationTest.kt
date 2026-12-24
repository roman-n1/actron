@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.domain.CitySearchRepository
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.CommandId
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class OfflineWeatherStoreObservationTest {
    @Test
    fun slowReaderDoesNotBlockTheRealStoreOrHideTheLastDroppedCommit() =
        runTest {
            var requests = 0
            val session =
                offlineObservationSession {
                    requests++
                    awaitCancellation()
                }
            val view = OfflineWeatherObservationView()
            val started = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val reader =
                launch {
                    started.await()
                    view.accept(session.queue.poll())
                    entered.complete(Unit)
                    resume.await()
                    view.accept(session.queue.poll())
                    view.accept(session.queue.poll())
                }
            try {
                session.store.start()
                runCurrent()
                started.complete(Unit)
                entered.await()
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), view.status)

                session.store.dispatch(CitySearchAction.ChangeQuery("Synthetic private input"))

                runCurrent()
                advanceTimeBy(349.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Debouncing>(session.store.state.value.context)
                assertEquals(0, requests)
                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Loading>(session.store.state.value.context)
                assertEquals(1, requests)
                assertEquals(1L, session.queue.droppedCount)

                resume.complete(Unit)
                reader.join()
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Debouncing, 1), view.status)
            } finally {
                reader.cancelAndJoin()
                session.close()
            }
        }

    @Test
    fun latestViewCatchesUpAfterTheStoreBecomesQuietWithoutRepeatingWork() =
        runTest {
            var requests = 0
            val response = CompletableDeferred<List<CityOption>>()
            val session =
                offlineObservationSession(OfflineObservationDelivery.LatestSnapshot) {
                    requests++
                    response.await()
                }
            val view = OfflineWeatherObservationView()
            try {
                session.store.start()
                runCurrent()
                view.accept(session.queue.poll())
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), view.status)

                // Stop reading while real committed updates fill the one-slot queue.
                session.store.dispatch(CitySearchAction.ChangeQuery("Synthetic private input"))
                runCurrent()
                assertIs<CitySearchState.Debouncing>(session.store.state.value.context)
                advanceTimeBy(350.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Loading>(session.store.state.value.context)
                assertEquals(1, requests)
                response.complete(emptyList())
                runCurrent()
                assertIs<CitySearchState.Success>(session.store.state.value.context)
                assertEquals(2L, session.queue.droppedCount)

                // No further input, no redispatch and no invented intermediate steps.
                view.accept(session.queue.poll())
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 2), view.status)
                view.accept(session.queue.poll())
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 2), view.status)
                assertEquals(1, requests)
            } finally {
                session.close()
            }
            view.accept(session.queue.poll())
            assertEquals(OfflineObservationViewStatus.Disconnected, view.status)
        }

    @Test
    fun endingAnActiveSessionCancelsTheRequestAndDiscardsItsPendingObservation() =
        runTest {
            val requestStarted = CompletableDeferred<Unit>()
            val requestFinished = CompletableDeferred<Unit>()
            val response = CompletableDeferred<List<CityOption>>()
            val session =
                offlineObservationSession {
                    requestStarted.complete(Unit)
                    try {
                        response.await()
                    } finally {
                        requestFinished.complete(Unit)
                    }
                }

            try {
                session.store.start()
                runCurrent()
                assertEquals(OfflineSearchPhase.Idle, assertIs<OfflineObservationPoll.Ready>(session.queue.poll()).observation.phase)

                session.store.dispatch(CitySearchAction.ChangeQuery("Synthetic city"))
                runCurrent()
                assertEquals(OfflineSearchPhase.Debouncing, assertIs<OfflineObservationPoll.Ready>(session.queue.poll()).observation.phase)
                advanceTimeBy(350.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Loading>(session.store.state.value.context)
                assertTrue(requestStarted.isCompleted)
                assertFalse(requestFinished.isCompleted)
                // Leave Loading unread while closing the session.
            } finally {
                session.close()
            }

            assertTrue(requestFinished.isCompleted)
            assertEquals(OfflineObservationPoll.Closed, session.queue.poll())

            assertTrue(response.complete(emptyList()))
            runCurrent()
            assertEquals(OfflineObservationPoll.Closed, session.queue.poll())
        }

    @Test
    fun endingAnIdleSessionDoesNotDependOnAnAbandonedCommandNotification() =
        runTest {
            val session = offlineObservationSession { error("Idle must not call the repository") }
            try {
                session.store.start()
                runCurrent()
                assertIs<OfflineObservationPoll.Ready>(session.queue.poll())
                session.store.dispatch(CitySearchAction.Retry)
                runCurrent()
                assertEquals(OfflineObservationPoll.Drained(1), session.queue.poll())
            } finally {
                session.close()
            }
            assertFalse(session.observer.reportedAbandonedWork)
            assertEquals(OfflineObservationPoll.Closed, session.queue.poll())

            val fresh = offlineObservationSession { error("Idle must not call the repository") }
            try {
                fresh.store.start()
                runCurrent()
                assertEquals(
                    OfflineSearchObservation(1, OfflineSearchPhase.Idle),
                    assertIs<OfflineObservationPoll.Ready>(fresh.queue.poll()).observation,
                )
            } finally {
                fresh.close()
            }
        }
}

private fun TestScope.offlineObservationSession(
    delivery: OfflineObservationDelivery = OfflineObservationDelivery.Ordered,
    repository: CitySearchRepository,
): OfflineObservationSession {
    val queue = OfflineWeatherObservationPipe(1, delivery)
    val observer = CommittedCitySearchObserver(queue)
    val store =
        MachineStore(
            CitySearchMachine.create(repository),
            CitySearchState.Idle(),
            backgroundScope,
            clock = MachineClock.monotonic(testScheduler.timeSource),
            coroutineContext = coroutineContext,
            observers = listOf(observer),
        )
    return OfflineObservationSession(store, queue, observer)
}

private class OfflineObservationSession(
    val store: MachineStore<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
    val queue: OfflineWeatherObservationPipe,
    val observer: CommittedCitySearchObserver,
) {
    suspend fun close() {
        queue.close()
        store.closeAndJoin()
    }
}

private class CommittedCitySearchObserver(
    private val queue: OfflineWeatherObservationPipe,
) : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
    @Volatile
    var reportedAbandonedWork: Boolean = false
        private set

    override fun onCommitted(
        input: InputAttribution,
        machineInput: MachineInput<CitySearchAction>,
        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
    ) = queue.observe(decision.snapshot.context)

    override fun onClosed(
        queued: List<CommandId>,
        running: List<CommandId>,
    ) {
        reportedAbandonedWork = true
    }
}
