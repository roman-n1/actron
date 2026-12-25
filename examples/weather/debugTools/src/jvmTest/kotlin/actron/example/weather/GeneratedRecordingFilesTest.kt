package actron.example.weather

import actron.example.weather.app.debug.ImportedWeatherRecording
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingFrame
import actron.timetravel.HistorySelection
import actron.timetravel.HistoryTimeline
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Import these output files in Weather's inspector to inspect automatically discovered paths. */
class GeneratedRecordingFilesTest {
    @Test fun writesImportableSearchAndIndependentWeatherScenarios() =
        runTest {
            val directory = File("build/generated-scenarios").apply { mkdirs() }
            val search = GeneratedWeatherScenarios.search(scope = this)
            val weather = GeneratedWeatherScenarios.weather(scope = this)
            val retryPath = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
            val recordings =
                mapOf(
                    "late-search-results" to searchRecording(trace = search),
                    "current-weather-success" to weatherRecording(trace = weather),
                    "city-search-retry-path" to searchRecording(trace = retryPath.trace),
                )
            for ((name, recording) in recordings) {
                val file = File(directory, "$name.actron.json")
                val bytes = WeatherRecording.codec.encode(recording)
                WeatherRecording.import(bytes)
                file.writeBytes(bytes)
                println("Generated scenario recording: ${file.absolutePath}")
            }

            val imported = WeatherRecording.import(File(directory, "city-search-retry-path.actron.json").readBytes())
            val compose = ImportedWeatherRecording("retry", imported).panel
            val entries = HistoryTimeline.fromRecording(imported).entries.value
            assertEquals(entries.first().id, compose.selection.single().id)
            var shared = HistorySelection<WeatherRecordingFrame>()
            for (entry in listOf(entries.first(), entries.last(), entries.first())) {
                shared = shared.select(entry)
                compose.select(entry)
                assertEquals(entry.id, compose.selection.single().id)
                val preview = buildList { shared.withPreview { add(it) } }.single()
                assertEquals(entry.id, preview.id)
                assertEquals(
                    preview.snapshot.screen,
                    compose.preview
                        .single()
                        .snapshot.screen,
                )
            }
        }
}
