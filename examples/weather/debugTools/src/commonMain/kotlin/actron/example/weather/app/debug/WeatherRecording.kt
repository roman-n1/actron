package actron.example.weather.app.debug

import actron.example.weather.feature.cities.data.LocalCitySearchRepository
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherMachine
import actron.example.weather.feature.hourlyforecast.presentation.HourlyForecastMachine
import actron.example.weather.feature.weather.data.SampleHourlyRepository
import actron.example.weather.feature.weather.data.SampleWeatherRepository
import actron.example.weather.feature.weather.presentation.CityWeatherMachine
import actron.example.weather.feature.weather.presentation.WeatherContext
import actron.example.weather.feature.weatheradvice.presentation.WeatherAdviceMachine
import actron.statechart.StateId
import actron.statechart.machine.TransitionId
import actron.timetravel.*
import actron.timetravel.compose.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** No checkpoints, commands, credentials, or executor handles are part of an imported snapshot. */
@Serializable
sealed interface WeatherDisplay {
    @Serializable data class Search(
        val state: CitySearchState,
    ) : WeatherDisplay

    @Serializable data class Weather(
        val state: WeatherContext,
    ) : WeatherDisplay
}

@Serializable
data class WeatherRecordingFrame(
    val screen: WeatherDisplay,
    val active: List<String>,
    val hits: Map<Int, Long>,
)

object WeatherRecording {
    private val machines =
        listOf(
            CitySearchMachine.create(LocalCitySearchRepository),
            CityWeatherMachine.create(),
            CurrentWeatherMachine.create(SampleWeatherRepository),
            HourlyForecastMachine.create(SampleHourlyRepository),
            WeatherAdviceMachine.create(SampleWeatherRepository),
        )
    private val machineCharts = machines.associate { it.id.value to it.chart }
    val definitions = machines.map { it.chart.historyDefinition(it.id.value, it.version.value) }

    // Display schema plus machine versions/graphs reject incompatible files before preview.
    val codec = HistoryRecordingCodec(schema = "actron.weather.display/3", serializer = WeatherRecordingFrame.serializer(), definitions = definitions)
    private val readableJson = Json { prettyPrint = true }

    fun export(
        history: WeatherHistory,
        at: kotlin.time.Instant =
            kotlin.time.Clock.System
                .now(),
    ): ByteArray = encodeForExport(snapshot(history, at))

    internal fun prepareShare(
        recording: HistoryRecording<WeatherRecordingFrame>,
        level: WeatherShareLevel = WeatherShareLevel.Strict,
    ): PreparedWeatherShare {
        val safe = import(prepareWeatherDiagnosticShare(recording, level))
        return PreparedWeatherShare(encodeForExport(safe).decodeToString(), level)
    }

    internal fun snapshot(
        history: WeatherHistory,
        at: kotlin.time.Instant =
            kotlin.time.Clock.System
                .now(),
    ): HistoryRecording<WeatherRecordingFrame> {
        val entries =
            history.timeline.entries.value.map { entry ->
                val screen = entry.snapshot.screen
                val graph = history.graph(entry)
                val active = if (graph is HistoryGraph.Machine) graph.active.map { it.value } else emptyList()
                val hits =
                    entry.snapshot.coverage.values
                        .firstOrNull { it.definition.value == entry.machine.stableId }
                        ?.hits
                        .orEmpty()
                        .mapKeys { it.key.index }
                HistoryRecord(entry.id, entry.machine, entry.branch, entry.at.toString(), entry.details, WeatherRecordingFrame(screen, active, hits))
            }
        return HistoryRecording(codec.schema, entries, history.exportSettings.metadata(at), definitions = definitions)
    }

    internal fun encodeForExport(recording: HistoryRecording<WeatherRecordingFrame>): ByteArray {
        val compact = codec.encode(recording)
        val tree = readableJson.parseToJsonElement(compact.decodeToString())
        val readable = readableJson.encodeToString(JsonElement.serializer(), tree).encodeToByteArray()
        // Whitespace must not make an otherwise valid recording too large to reopen.
        return if (readable.size <= codec.maxBytes) readable else compact
    }

    fun import(bytes: ByteArray): HistoryRecording<WeatherRecordingFrame> =
        codec.decode(bytes).also { recording ->
            recording.entries.forEach { entry ->
                val chart =
                    machineCharts[entry.machine.stableId] ?: throw IllegalArgumentException("Unknown Weather machine")
                require(entry.snapshot.active.all { chart.hasNode(StateId(it)) }) { "Unknown active state" }
                require(entry.snapshot.hits.all { (index, count) -> index in chart.transitions.indices && count > 0 }) { "Invalid transition coverage" }
            }
        }

    internal fun shareFrame(
        stableId: String,
        frame: WeatherRecordingFrame,
    ): WeatherRecordingFrame {
        val chart = machineCharts.getValue(stableId)
        val active = chart.states.map { it.id.value }.filter { it in frame.active }
        val hits =
            chart.transitions.indices
                .filter { (frame.hits[it] ?: 0L) > 0L }
                .associateWith { 1L }
        return WeatherRecordingFrame(redactWeatherScreen(frame.screen), active, hits)
    }

    fun graph(entry: HistoryEntry<WeatherRecordingFrame>): HistoryGraph =
        HistoryGraph.Machine(
            machineCharts.getValue(entry.machine.stableId),
            entry.snapshot.active
                .map(::StateId)
                .toSet(),
            HistoryGraphCoverage.Recorded(entry.snapshot.hits.mapKeys { TransitionId(it.key) }),
        )
}
