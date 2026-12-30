package actron.example.weather.app.debug

import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.core.mvi.RequestState
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.domain.HourlyForecast
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.presentation.WeatherContext
import actron.example.weather.feature.weatheradvice.presentation.WeatherAdvicePhase
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryMachine
import actron.timetravel.HistoryRecord
import actron.timetravel.HistoryRecording
import actron.timetravel.HistoryRecordingMetadata
import kotlin.time.Instant

internal const val WEATHER_STRICT_PROJECT = "Weather (redacted)"
internal const val WEATHER_SHARE_FILENAME = "Weather-redacted.actron.json"

/** Strict is the existing protected share contract. Other choices are local files only. */
internal enum class WeatherShareLevel {
    Strict,
    HiddenCities,
    CityAliases,
    RetainCityNames,
}

internal class PreparedWeatherShare(
    val text: String,
    val level: WeatherShareLevel = WeatherShareLevel.Strict,
) {
    val fileName: String get() = if (level == WeatherShareLevel.Strict) WEATHER_SHARE_FILENAME else "Weather-${level.name}.actron.json"

    fun bytes(): ByteArray = text.encodeToByteArray()
}

private val placeholderCity = City("Redacted", 0.0, 0.0)
private val redactedFailure = RequestFailure.Unavailable("Redacted")
private val hiddenDetails = HistoryDetails("Redacted", "Redacted", "Display only", emptyList(), emptyList())

/** Allowlist for a single share; construct fresh DTOs instead of copying user-provided data. */
internal fun projectWeatherForShare(
    source: HistoryRecording<WeatherRecordingFrame>,
): HistoryRecording<WeatherRecordingFrame> {
    require(source.schema == WeatherRecording.codec.schema && source.definitions == WeatherRecording.definitions) {
        "Cannot share an incompatible Weather recording"
    }
    source.validate()
    val machineNumbers = mutableMapOf<Long, Long>()
    val branchNumbers = mutableMapOf<Long, Long>()
    val entries =
        source.entries.mapIndexed { index, entry ->
            val stableId = entry.machine.stableId
            require(WeatherRecording.definitions.any { it.id == stableId }) { "Cannot share an unknown Weather machine" }
            val machine = machineNumbers.getOrPut(entry.machine.id) { machineNumbers.size.toLong() + 1 }
            val branch = branchNumbers.getOrPut(entry.branch) { branchNumbers.size.toLong() }
            HistoryRecord(
                id = index.toLong() + 1,
                machine = HistoryMachine(machine, "$stableId #$machine", stableId),
                branch = branch,
                at = Instant.fromEpochMilliseconds(index.toLong()).toString(),
                details = hiddenDetails,
                snapshot = WeatherRecording.shareFrame(stableId, entry.snapshot),
            )
        }
    return HistoryRecording(
        schema = WeatherRecording.codec.schema,
        entries = entries,
        metadata = HistoryRecordingMetadata(WEATHER_STRICT_PROJECT, Instant.fromEpochMilliseconds(0).toString()),
        definitions = WeatherRecording.definitions,
    )
}

internal fun isStrictWeatherProjection(source: HistoryRecording<WeatherRecordingFrame>): Boolean = runCatching { source == projectWeatherForShare(source) }.getOrDefault(false)

internal fun redactWeatherScreen(screen: WeatherDisplay): WeatherDisplay =
    when (screen) {
        is WeatherDisplay.Search -> {
            WeatherDisplay.Search(redactSearch(screen.state))
        }

        is WeatherDisplay.Weather -> {
            WeatherDisplay.Weather(
                WeatherContext(
                    city = placeholderCity,
                    current = redactRequest(screen.state.current, WeatherReading(placeholderCity, 0.0, 0.0, 0.0, 0, "")),
                    hourly = redactRequest(screen.state.hourly, HourlyForecast(placeholderCity, emptyList())),
                    advice = redactAdvice(screen.state.advice),
                ),
            )
        }
    }

private fun redactSearch(state: CitySearchState): CitySearchState =
    when (state) {
        is CitySearchState.Idle -> CitySearchState.Idle()
        is CitySearchState.QueryChanged -> CitySearchState.QueryChanged("", 0)
        is CitySearchState.Debouncing -> CitySearchState.Debouncing("", 0)
        is CitySearchState.Loading -> CitySearchState.Loading("", 0)
        is CitySearchState.Success -> CitySearchState.Success("", 0, emptyList())
        is CitySearchState.Error -> CitySearchState.Error("", 0, redactedFailure)
    }

private fun <T : Any> redactRequest(
    state: RequestState<T>,
    placeholder: T,
): RequestState<T> =
    when (state) {
        RequestState.Idle -> RequestState.Idle
        RequestState.Ready -> RequestState.Ready
        RequestState.Loading -> RequestState.Loading
        is RequestState.Success -> RequestState.Success(placeholder)
        is RequestState.Error -> RequestState.Error(redactedFailure)
    }

private fun redactAdvice(state: WeatherAdvicePhase): WeatherAdvicePhase =
    when (state) {
        WeatherAdvicePhase.Ready -> WeatherAdvicePhase.Ready
        WeatherAdvicePhase.Loading -> WeatherAdvicePhase.Loading
        WeatherAdvicePhase.Hidden -> WeatherAdvicePhase.Hidden
        is WeatherAdvicePhase.Visible -> WeatherAdvicePhase.Visible(emptyList())
        WeatherAdvicePhase.Dismissed -> WeatherAdvicePhase.Dismissed
        is WeatherAdvicePhase.Error -> WeatherAdvicePhase.Error(redactedFailure)
    }
