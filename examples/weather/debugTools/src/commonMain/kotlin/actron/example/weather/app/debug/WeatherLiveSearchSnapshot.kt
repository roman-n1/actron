package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryMachine
import actron.timetravel.HistoryRecord
import actron.timetravel.HistoryRecording
import actron.timetravel.HistoryRecordingMetadata
import kotlin.time.Instant

/**
 * Example debug boundary for one committed City Search display snapshot.
 * Uses the same redaction and recording schema as the existing read-only Inspector.
 * Capture is bounded and does not serialize or perform I/O in the Store observer.
 */
object WeatherLiveSearchSnapshot {
    const val MAX_BYTES = 64 * 1024
    private const val MACHINE = "city-search"
    private val epoch = Instant.fromEpochMilliseconds(0).toString()
    private val version = WeatherRecording.definitions.single { it.id == MACHINE }.version

    fun capture(decision: Decision<CitySearchState, Unit, CitySearchEvent>): WeatherRecordingFrame {
        val snapshot = decision.snapshot
        require(decision.isHandled && snapshot.definition.value == MACHINE)
        require(version == snapshot.version.value)
        return WeatherRecording.shareFrame(
            MACHINE,
            WeatherRecordingFrame(
                WeatherDisplay.Search(snapshot.context),
                snapshot.configuration.active.map { it.value },
                // Presence in THIS committed decision, not accumulated history coverage.
                decision.transitions.associate { it.index to 1L },
            ),
        )
    }

    /** Reject a caller-supplied unsanitized frame rather than silently putting it on the wire. */
    fun encode(frame: WeatherRecordingFrame): ByteArray {
        require(frame.screen is WeatherDisplay.Search && frame == WeatherRecording.shareFrame(MACHINE, frame))
        return WeatherRecording.codec.encode(recording(frame)).also { require(it.size in 1..MAX_BYTES) }
    }

    fun decode(bytes: ByteArray): WeatherRecordingFrame {
        require(bytes.size in 1..MAX_BYTES)
        val decoded = WeatherRecording.import(bytes)
        require(decoded.entries.size == 1)
        val entry = decoded.entries.single()
        require(entry.machine.stableId == MACHINE && entry.snapshot.screen is WeatherDisplay.Search)
        // Reject valid but unsafe local recordings and metadata, not just malformed JSON.
        require(decoded == projectWeatherForShare(decoded))
        return entry.snapshot
    }

    private fun recording(frame: WeatherRecordingFrame): HistoryRecording<WeatherRecordingFrame> =
        projectWeatherForShare(
            HistoryRecording(
                schema = WeatherRecording.codec.schema,
                entries = listOf(HistoryRecord(1, HistoryMachine(1, MACHINE, MACHINE), 0, epoch, HistoryDetails("", "", "", emptyList(), emptyList()), frame)),
                metadata = HistoryRecordingMetadata("Weather", epoch),
                definitions = WeatherRecording.definitions,
            ),
        )
}
