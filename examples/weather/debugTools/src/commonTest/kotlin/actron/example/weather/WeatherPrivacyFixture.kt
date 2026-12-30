package actron.example.weather

import actron.example.weather.app.debug.SEARCH_RESPONSE_REVISION
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingFrame
import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.feature.cities.data.LocalCitySearchRepository
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.presentation.WeatherContext
import actron.timetravel.HistoryRecording
import actron.timetravel.StateField

internal const val PRIVATE_ALPHA = "Synthetic Alpha"
internal const val PRIVATE_BETA = "Synthetic Beta"
internal const val PRIVATE_TOKEN = "PRIVATE-WEATHER-TOKEN-123"
internal val privateCityA = City(PRIVATE_ALPHA, 12.345, 23.456)
internal val privateCityB = City(PRIVATE_BETA, 34.567, 45.678)

/** A deliberately faulty *display* archive, not a bypass of the real CitySearch guard. */
internal fun faultyWeatherPrivacyRecording(): HistoryRecording<WeatherRecordingFrame> {
    val source = WeatherRecording.snapshot(recordingHistory())
    val initial = source.entries.first()
    val machine = CitySearchMachine.create(LocalCitySearchRepository)
    val states =
        listOf(
            CitySearchState.Loading(PRIVATE_ALPHA, 41),
            CitySearchState.Loading(PRIVATE_BETA, 42),
            CitySearchState.Success(PRIVATE_BETA, 42, listOf(CityOption(privateCityA), CityOption(privateCityB), CityOption(privateCityA))),
            CitySearchState.Success("Partial secret query", 43, emptyList()),
            CitySearchState.Error(PRIVATE_ALPHA, 44, RequestFailure.Unavailable("Bearer $PRIVATE_TOKEN")),
            CitySearchState.Loading(PRIVATE_ALPHA, 45),
        )
    val searchEntries =
        states.mapIndexed { index, state ->
            val snapshot = machine.initialSnapshot(state)
            initial.copy(
                id = index + 1L,
                details =
                    initial.details.copy(
                        before = listOf(StateField("authorization", "Bearer $PRIVATE_TOKEN")),
                        after =
                            listOf(StateField("revision", state.revision.toString())) +
                                if (index == 2) listOf(StateField(SEARCH_RESPONSE_REVISION, "41")) else emptyList(),
                    ),
                snapshot = initial.snapshot.copy(screen = WeatherDisplay.Search(state), active = snapshot.configuration.active.map { it.value }),
            )
        }
    val weather = source.entries.last()
    return source.copy(entries = searchEntries + weather.copy(id = states.size + 1L, snapshot = weather.snapshot.copy(screen = WeatherDisplay.Weather(WeatherContext(privateCityA)))))
}
