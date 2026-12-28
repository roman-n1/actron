package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class OfflineWeatherObservationPipeTest {
    @Test
    fun aStalledViewerCannotBlockAnActualSearchAndSeesTheMissingUpdate() =
        runTest {
            val source = CitySearchSimulation()
            val pipe = OfflineWeatherObservationPipe(1)
            val entered = CompletableDeferred<Unit>()
            val allowReceiver = CompletableDeferred<Unit>()
            val viewed = mutableListOf<OfflineSearchObservation>()
            pipe.observe(source.snapshot.context)
            val viewer =
                launch {
                    viewed += assertIs<OfflineObservationPoll.Ready>(pipe.poll()).observation
                    entered.complete(Unit)
                    allowReceiver.await()
                    viewed += assertIs<OfflineObservationPoll.Ready>(pipe.poll()).observation
                }
            try {
                entered.await()

                source.dispatch(CitySearchAction.ChangeQuery("Synthetic private query"))
                pipe.observe(source.snapshot.context)
                source.advance(350.milliseconds)
                assertIs<CitySearchState.Loading>(source.snapshot.context)
                pipe.observe(source.snapshot.context)
                assertEquals(1L, pipe.droppedCount)
                assertEquals(listOf(OfflineSearchObservation(1, OfflineSearchPhase.Idle)), viewed)

                allowReceiver.complete(Unit)
                viewer.join()
                pipe.observe(source.snapshot.context)
                viewed += assertIs<OfflineObservationPoll.Ready>(pipe.poll()).observation
                assertEquals(
                    listOf(
                        OfflineSearchObservation(1, OfflineSearchPhase.Idle),
                        OfflineSearchObservation(2, OfflineSearchPhase.Debouncing),
                        OfflineSearchObservation(4, OfflineSearchPhase.Loading),
                    ),
                    viewed,
                )
            } finally {
                pipe.close()
                viewer.cancelAndJoin()
            }
            pipe.observe(source.snapshot.context)
            assertEquals(OfflineObservationPoll.Closed, pipe.poll())
            assertEquals(1L, pipe.droppedCount)
            assertTrue(viewer.isCompleted)
        }

    @Test
    fun endingTheSessionDiscardsQueuedObservations() {
        val pipe = OfflineWeatherObservationPipe(1)
        assertEquals(OfflineObservationPoll.Drained(0), pipe.poll())
        pipe.observe(CitySearchSimulation().snapshot.context)
        pipe.close()
        assertEquals(OfflineObservationPoll.Closed, pipe.poll())
        assertEquals(0L, pipe.droppedCount)
    }
}
