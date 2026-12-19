package actron.example.weather

import actron.example.weather.app.debug.HistoryFileResult
import actron.example.weather.app.debug.WEATHER_SHARE_FILENAME
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingViewer
import actron.example.weather.app.debug.WeatherShareDelivery
import actron.example.weather.app.debug.WeatherSharePreview
import actron.example.weather.app.debug.WeatherShareSender
import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.core.mvi.RequestState
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.domain.ForecastHour
import actron.example.weather.feature.weather.domain.HourlyForecast
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.presentation.WeatherContext
import actron.example.weather.feature.weatheradvice.presentation.WeatherAdvicePhase
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryExportSettings
import actron.timetravel.StateField
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class WeatherShareProjectionTest {
    @Test
    fun onlyTheCurrentConfirmedPreviewCanBeSentAndReceivesExactlyThoseBytes() =
        runTest {
            val history = recordingHistory()
            val viewer = WeatherRecordingViewer()
            val writes = mutableListOf<ByteArray>()
            val sender =
                WeatherShareSender {
                    writes += it
                    WeatherShareDelivery.Written
                }
            viewer.prepareShare(history)
            val cancelled = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            viewer.cancelShare()
            viewer.prepareShare(history)
            val confirmed = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            viewer.sendPrepared(cancelled, sender)
            assertTrue(writes.isEmpty())
            val latest =
                history.timeline.entries.value
                    .last()
            history.timeline.append(latest.machine, latest.branch, latest.details, latest.snapshot)
            viewer.sendPrepared(confirmed, sender)
            viewer.sendPrepared(confirmed, sender)
            assertContentEquals(confirmed.bytes(), writes.single())
            assertFalse(writes.single().decodeToString().contains("Москва"))
        }

    @Test
    fun livePreviewDoesNotSaveAndKeepsTheOriginalTimeline() {
        val history = recordingHistory()
        val files = RecordingTestFiles(HistoryFileResult.Cancelled)
        val viewer = WeatherRecordingViewer()
        val original = history.timeline.entries.value
        viewer.prepareShare(history)
        val preview = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
        assertTrue(files.saved.isEmpty())
        viewer.cancelShare()
        viewer.save(files)
        assertTrue(files.saved.isEmpty())

        viewer.prepareShare(history)
        assertContentEquals(preview.bytes(), assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared.bytes())
        val newest = original.last()
        history.timeline.append(newest.machine, newest.branch, newest.details, newest.snapshot)
        viewer.save(files)
        assertContentEquals(preview.bytes(), files.saved)
        assertEquals(WEATHER_SHARE_FILENAME, files.savedName)
        assertFalse(files.saved.decodeToString().contains("Москва"))
        assertEquals(
            original,
            history.timeline.entries.value
                .dropLast(1),
        )
        assertEquals(original.size + 1, history.timeline.entries.value.size)
    }

    @Test
    fun reExportUsesTheExactPreviewAndDropsNestedCanariesWithoutRewritingTheImport() {
        val canary = "SECRET-Weather-Адрес"
        val city = City(canary, 61.123456, -73.654321)
        val at = Instant.parse("2026-02-13T21:46:05Z")
        val entries = WeatherRecording.snapshot(recordingHistory(), at).entries
        val details =
            HistoryDetails(
                input = canary,
                source = canary,
                outcome = canary,
                before = listOf(StateField(canary, canary)),
                after = listOf(StateField(canary, canary)),
                operations = listOf(canary),
                explanation = canary,
            )
        val search =
            entries.first().copy(
                id = 42,
                branch = 19,
                at = at.toString(),
                machine = entries.first().machine.copy(id = 543, name = canary),
                details = details,
                snapshot = entries.first().snapshot.copy(screen = WeatherDisplay.Search(CitySearchState.Success(canary, 273, listOf(CityOption(city, canary))))),
            )
        val weather =
            entries.last().copy(
                id = 43,
                branch = 19,
                at = at.toString(),
                machine = entries.last().machine.copy(name = canary),
                details = details,
                snapshot =
                    entries.last().snapshot.copy(
                        screen =
                            WeatherDisplay.Weather(
                                WeatherContext(
                                    city,
                                    current = RequestState.Success(WeatherReading(city, 14.5522, 9.0, 3.0, 2, canary, canary)),
                                    hourly = RequestState.Success(HourlyForecast(city, listOf(ForecastHour(canary, 1.0, 3.0, 9)))),
                                    advice = WeatherAdvicePhase.Error(RequestFailure.Unavailable(canary)),
                                ),
                            ),
                    ),
            )
        val recording =
            WeatherRecording.snapshot(recordingHistory(), at).copy(
                entries = listOf(search, weather, search.copy(id = 44)),
                metadata = HistoryExportSettings(canary).metadata(at),
            )
        val files = RecordingTestFiles(HistoryFileResult.Opened("$canary.json", WeatherRecording.codec.encode(recording)))
        val viewer = WeatherRecordingViewer()
        viewer.open(files)
        val imported = viewer.imported.single()
        files.next = HistoryFileResult.Cancelled
        viewer.prepareShare(recordingHistory())
        val preview = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
        assertTrue(files.saved.isEmpty())
        viewer.save(files)
        assertContentEquals(preview.bytes(), files.saved)
        assertEquals(WEATHER_SHARE_FILENAME, files.savedName)
        for (marker in listOf(canary, "61.123456", "-73.654321", "14.5522", at.toString())) {
            assertFalse(marker in files.saved.decodeToString(), "Leaked synthetic marker: $marker")
        }
        val safe = WeatherRecording.import(files.saved)
        assertEquals(listOf(1L, 2L, 3L), safe.entries.map { it.id })
        assertEquals(listOf(1L, 2L, 1L), safe.entries.map { it.machine.id })
        assertEquals(listOf(0L, 0L, 0L), safe.entries.map { it.branch })
        assertEquals(
            search.snapshot.active.toSet(),
            safe.entries
                .first()
                .snapshot.active
                .toSet(),
        )
        assertTrue(safe.entries.all { it.details.before.isEmpty() && it.details.explanation.isEmpty() })
        assertSame(imported, viewer.imported.single())
        assertEquals(recording, imported.recording)
    }
}
