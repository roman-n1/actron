package actron.example.weather.app.debug

import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.core.mvi.RequestState
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryRecord
import actron.timetravel.HistoryRecording
import actron.timetravel.RecordingIdentityNamespace
import actron.timetravel.RecordingPrivacyContext
import actron.timetravel.RecordingPrivacyRule
import actron.timetravel.StateField
import actron.timetravel.prepareSharedRecording

/** Strict is the existing protected share contract. Other choices are local files only. */
internal enum class WeatherShareLevel {
    Strict,
    HiddenCities,
    CityAliases,
    RetainCityNames,
}

/**
 * The Weather app owns representation, not the machine. Only known city names (including unambiguous exact queries) are
 * optionally retained; all other data use the existing strict projections.
 */
internal fun prepareWeatherDiagnosticShare(
    source: HistoryRecording<WeatherRecordingFrame>,
    level: WeatherShareLevel,
): ByteArray {
    if (level == WeatherShareLevel.Strict) return WeatherRecording.codec.encode(projectWeatherForShare(source))
    require(!isStrictWeatherProjection(source)) { "Strict recordings cannot recover omitted fields" }
    val projector = WeatherCityPrivacy(level, source)
    val rules =
        WeatherRecording.definitions.associateWith {
            RecordingPrivacyRule<WeatherRecordingFrame> { entry, context ->
                val safe = WeatherRecording.shareFrame(entry.machine.stableId, entry.snapshot)
                entry.copy(
                    details = projector.details(entry, context),
                    snapshot = safe.copy(screen = projector.screen(entry.snapshot.screen, safe.screen, entry.machine.id, context)),
                )
            }
        }
    return WeatherRecording.codec.prepareSharedRecording(source, rules) { projected, _ ->
        // The global allowlist still owns metadata, free-text details, identifiers and timestamps.
        val strict = projectWeatherForShare(source)
        strict.copy(
            metadata = strict.metadata.copy(projectName = "Weather (${level.name})"),
            entries = strict.entries.zip(projected.entries) { safe, entry -> safe.copy(snapshot = entry.snapshot, details = entry.details) },
        )
    }
}

private class WeatherCityPrivacy(
    private val level: WeatherShareLevel,
    source: HistoryRecording<WeatherRecordingFrame>,
) {
    // Pre-index complete known names so a query before its result can refer to the same city.
    // City identity includes coordinates, never the displayed name alone.
    private val cities =
        source.entries
            .flatMap { cities(it.snapshot.screen) }
            .distinct()
    private val byName = cities.groupBy { it.name.trim().lowercase() }
    private val cityIdentity = RecordingIdentityNamespace<City>()
    private val queryIdentity = RecordingIdentityNamespace<String>()
    private val revisionIdentity = RecordingIdentityNamespace<WeatherRequestIdentity>()

    fun details(
        entry: HistoryRecord<WeatherRecordingFrame>,
        context: RecordingPrivacyContext,
    ): HistoryDetails {
        if (entry.machine.stableId != "city-search") return HistoryDetails("Redacted", "Redacted", "Display only", emptyList(), emptyList())
        val before = requestFields(entry.details.before, entry.machine.id, context)
        val after = requestFields(entry.details.after, entry.machine.id, context)
        return HistoryDetails("Search", "Display only", "Redacted", before, after)
    }

    private fun requestFields(
        fields: List<StateField>,
        machine: Long,
        context: RecordingPrivacyContext,
    ): List<StateField> =
        fields.flatMap { field ->
            if (field.path == "revision" || field.path == SEARCH_RESPONSE_REVISION) {
                field.value
                    .toLongOrNull()
                    ?.let {
                        listOf(StateField(field.path, context.index(revisionIdentity, WeatherRequestIdentity(machine, it)).toString()))
                    }.orEmpty()
            } else {
                emptyList()
            }
        }

    fun screen(
        original: WeatherDisplay,
        safe: WeatherDisplay,
        machine: Long,
        context: RecordingPrivacyContext,
    ): WeatherDisplay =
        when (original) {
            is WeatherDisplay.Search -> {
                WeatherDisplay.Search(search(original.state, machine, context))
            }

            is WeatherDisplay.Weather -> {
                require(safe is WeatherDisplay.Weather)
                val city = city(original.state.city, context)
                val state = safe.state
                WeatherDisplay.Weather(
                    state.copy(
                        city = city,
                        current = mapRedacted(original.state.current, state.current) { raw, redacted -> redacted.copy(city = city(raw.city, context)) },
                        hourly = mapRedacted(original.state.hourly, state.hourly) { raw, redacted -> redacted.copy(city = city(raw.city, context)) },
                    ),
                )
            }
        }

    private fun <T : Any> mapRedacted(
        original: RequestState<T>,
        safe: RequestState<T>,
        update: (T, T) -> T,
    ): RequestState<T> = if (original is RequestState.Success && safe is RequestState.Success) RequestState.Success(update(original.value, safe.value)) else safe

    private fun search(
        state: CitySearchState,
        machine: Long,
        context: RecordingPrivacyContext,
    ): CitySearchState {
        val query = query(state.query, context)
        val revision = context.index(revisionIdentity, WeatherRequestIdentity(machine, state.revision))
        return when (state) {
            is CitySearchState.Idle -> CitySearchState.Idle(query, revision)
            is CitySearchState.QueryChanged -> CitySearchState.QueryChanged(query, revision)
            is CitySearchState.Debouncing -> CitySearchState.Debouncing(query, revision)
            is CitySearchState.Loading -> CitySearchState.Loading(query, revision)
            is CitySearchState.Success -> CitySearchState.Success(query, revision, state.results.map { CityOption(city(it.city, context)) })
            is CitySearchState.Error -> CitySearchState.Error(query, revision, RequestFailure.Unavailable("Redacted"))
        }
    }

    private fun query(
        value: String,
        context: RecordingPrivacyContext,
    ): String {
        if (value.isBlank()) return ""
        return when (level) {
            WeatherShareLevel.Strict, WeatherShareLevel.HiddenCities -> {
                "Hidden query"
            }

            WeatherShareLevel.CityAliases, WeatherShareLevel.RetainCityNames -> {
                val matches = byName[value.trim().lowercase()].orEmpty()
                if (matches.size == 1) city(matches.single(), context).name else "Query ${context.index(queryIdentity, value)}"
            }
        }
    }

    private fun city(
        original: City,
        context: RecordingPrivacyContext,
    ): City {
        val ordinal = context.index(cityIdentity, original)
        val label =
            when (level) {
                WeatherShareLevel.Strict, WeatherShareLevel.HiddenCities -> "Hidden city"
                WeatherShareLevel.CityAliases -> "City ${letterOrdinal(ordinal)}"
                WeatherShareLevel.RetainCityNames -> original.name
            }
        // Keep distinct selections separate without retaining real coordinates. These are
        // synthetic display-only identities, not actual geographic values.
        return City(label, 0.0, ordinal.toDouble() / 1_000_000)
    }

    private fun cities(screen: WeatherDisplay): List<City> =
        when (screen) {
            is WeatherDisplay.Search -> {
                when (val state = screen.state) {
                    is CitySearchState.Success -> state.results.map { it.city }
                    else -> emptyList()
                }
            }

            is WeatherDisplay.Weather -> {
                buildList {
                    add(screen.state.city)
                    val current = screen.state.current
                    val hourly = screen.state.hourly
                    if (current is RequestState.Success) add(current.value.city)
                    if (hourly is RequestState.Success) add(hourly.value.city)
                }
            }
        }

    private fun letterOrdinal(index: Long): String {
        var next = index
        val letters = StringBuilder()
        while (next > 0) {
            next--
            letters.append(('A'.code + (next % 26).toInt()).toChar())
            next /= 26
        }
        return letters.reverse().toString()
    }
}

private data class WeatherRequestIdentity(
    val machine: Long,
    val revision: Long,
)
