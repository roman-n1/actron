package actron.example.weather

import actron.example.weather.app.debug.ImportedWeatherRecording
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingFrame
import actron.timetravel.HistoryRecord
import actron.timetravel.HistoryRecording
import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.HistorySelection
import actron.timetravel.HistoryTimeline
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
            assertPortableRetryFixture(imported, directory)
        }
}

private fun assertPortableRetryFixture(
    imported: HistoryRecording<WeatherRecordingFrame>,
    directory: File,
) {
    // The scenario exporter owns the wire fixture; neither renderer converts a recording into new IDs.
    // Keep application graph definitions out of this display-only, test-only transport.
    val codec = HistoryRecordingCodec("actron.verification.weather-screen/1", JsonElement.serializer())
    val projection =
        HistoryRecording(
            schema = codec.schema,
            entries =
                imported.entries.map { entry ->
                    HistoryRecord(entry.id, entry.machine, entry.branch, entry.at, entry.details, screenJson(entry.snapshot.screen))
                },
            metadata = imported.metadata,
        )
    val encoded = codec.encode(projection)
    val entries = HistoryTimeline.fromRecording(codec.decode(encoded)).entries.value
    val compose = ImportedWeatherRecording("portable-retry", imported).panel
    val originals = HistoryTimeline.fromRecording(imported).entries.value
    assertEquals(originals.map { it.id }, entries.map { it.id })
    assertEquals(originals.first().id, compose.selection.single().id)
    var shared = HistorySelection<JsonElement>()
    for (index in listOf(0, entries.lastIndex, 0)) {
        shared = shared.select(entries[index])
        compose.select(originals[index])
        assertEquals(compose.selection.single().id, buildList { shared.withSelection { add(it.id) } }.single())
        assertEquals(
            compose.preview.single().id to screenJson(compose.preview.single().snapshot.screen),
            buildList { shared.withPreview { add(it.id to it.snapshot) } }.single(),
        )

        shared = shared.returnToLive()
        compose.returnToLive()
        assertEquals(compose.preview.map { it.id }, buildList { shared.withPreview { add(it.id) } })
        assertEquals(compose.selection.single().id, buildList { shared.withSelection { add(it.id) } }.single())

        shared = shared.previewSelected()
        compose.previewSelected()
        assertEquals(
            compose.preview.single().id to screenJson(compose.preview.single().snapshot.screen),
            buildList { shared.withPreview { add(it.id to it.snapshot) } }.single(),
        )
    }
    File(directory, "city-search-retry-path.portable-screen.actron.json").writeBytes(encoded)
}

private fun screenJson(screen: WeatherDisplay): JsonElement = Json.encodeToJsonElement(WeatherDisplay.serializer(), screen)
