package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class OfflineWeatherObservationViewTest {
    @Test
    fun aDropAtTheTailIsVisibleWithoutWaitingForAnotherTransition() {
        val source = CitySearchSimulation()
        val view = OfflineWeatherObservationView()
        OfflineWeatherObservationPipe(1).use { pipe ->
            view.accept(pipe.poll())
            assertEquals(OfflineObservationViewStatus.Waiting, view.status)

            pipe.observe(source.snapshot.context)
            source.dispatch(CitySearchAction.ChangeQuery("Synthetic private query"))
            pipe.observe(source.snapshot.context)
            source.advance(350.milliseconds)
            pipe.observe(source.snapshot.context)

            view.accept(pipe.poll())
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), view.status)
            repeat(2) { view.accept(pipe.poll()) }
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 2), view.status)

            pipe.observe(source.snapshot.context)
            view.accept(pipe.poll())
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 2), view.status)
            pipe.close()
            view.accept(pipe.poll())
            assertEquals(OfflineObservationViewStatus.Disconnected, view.status)
        }
    }

    @Test
    fun disconnectClearsTheViewAndAnIndependentSessionDoesNotInheritItsLoss() {
        val oldView = OfflineWeatherObservationView()
        val old = OfflineObservationPoll.Ready(OfflineSearchObservation(4, OfflineSearchPhase.Error))
        oldView.accept(old)
        oldView.accept(old)
        assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Error, 3), oldView.status)
        oldView.accept(OfflineObservationPoll.Closed)
        oldView.accept(old)
        assertEquals(OfflineObservationViewStatus.Disconnected, oldView.status)

        val freshView = OfflineWeatherObservationView()
        val fresh = OfflineObservationPoll.Ready(OfflineSearchObservation(1, OfflineSearchPhase.Idle))
        freshView.accept(fresh)
        assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), freshView.status)
    }
}
