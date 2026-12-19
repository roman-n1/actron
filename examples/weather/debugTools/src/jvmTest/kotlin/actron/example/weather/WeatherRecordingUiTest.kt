package actron.example.weather

import actron.example.weather.app.debug.HistoryFileResult
import actron.example.weather.app.debug.WeatherDebugLayout
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingViewer
import actron.example.weather.app.debug.readHistoryFile
import actron.example.weather.app.debug.writeHistoryFile
import actron.example.weather.app.theme.WeatherTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class WeatherRecordingUiTest {
    @Test fun importedScreensFollowSelectionWithoutLiveOrContinueControls() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val viewer = WeatherRecordingViewer()
            val files = RecordingTestFiles(HistoryFileResult.Opened("sample.json", WeatherRecording.export(history)))
            viewer.open(files)
            setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files, viewer = viewer) { Text("LIVE SESSION") } } } }
            onNodeWithTag("city-search").assertExists()
            onNodeWithTag("history-continue").assertDoesNotExist()
            onNodeWithTag("weather-causal-import-unavailable").assertExists()
            onNodeWithTag("history-live").assertDoesNotExist()
            onNodeWithTag("history-entry-2").performClick()
            onNodeWithTag("weather-city").assertTextContains(value = "Москва", substring = true)
            onNodeWithTag("history-graph-tab").performClick()
            onNodeWithTag("machine-graph").assertExists()
            onNodeWithTag("recording-close").performClick()
            onNodeWithText("LIVE SESSION").assertExists()
            runOnIdle {
                assertEquals(2, history.timeline.entries.value.size)
            }
        }

    @Test
    fun liveOnlyActionIsNotComposedForImportedOrHistoricalPreviews() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val viewer = WeatherRecordingViewer()
            val files = RecordingTestFiles(HistoryFileResult.Opened("sample.json", WeatherRecording.export(history)))
            viewer.open(files)
            setContent {
                WeatherTheme {
                    Box(Modifier.size(1300.dp, 1000.dp)) {
                        WeatherDebugLayout(history, files = files, viewer = viewer, liveInspectorActions = { Text("LIVE LAB ACTION") }) { Text("LIVE SESSION") }
                    }
                }
            }
            onNodeWithText("LIVE LAB ACTION").assertDoesNotExist()
            onNodeWithTag("recording-close").performClick()
            onNodeWithText("LIVE LAB ACTION").assertExists()
            runOnIdle {
                history.panel.select(
                    history.timeline.entries.value
                        .first(),
                )
            }
            onNodeWithText("LIVE LAB ACTION").assertDoesNotExist()
            onNodeWithTag("history-live").performClick()
            onNodeWithText("LIVE LAB ACTION").assertExists()
        }

    @Test
    fun exportShowsRedactedPreviewBeforeOpeningTheFilePicker() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val files = RecordingTestFiles(HistoryFileResult.Cancelled)
            setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files) { Text("LIVE SESSION") } } } }
            onNodeWithTag("recording-save").performClick()
            onNodeWithTag("recording-share-preview").assertExists()
            runOnIdle { assertTrue(files.saved.isEmpty()) }
            onNodeWithTag("recording-share-confirm").performClick()
            runOnIdle {
                assertTrue(files.saved.isNotEmpty())
                assertFalse(files.saved.decodeToString().contains("Москва"))
                assertEquals(2, WeatherRecording.import(files.saved).entries.size)
            }
        }

    @Test
    fun liveSequenceNavigatesToObservedDispatchAndBack() =
        runTest {
            withWeatherRefresh { history, root, _ ->
                history.panelVisible.value = true
                val entries = history.timeline.entries.value
                val recipient = entries.first { it.id > root && it.details.source == "Bridge" }
                val rootEntry = entries.single { it.id == root }
                val files = RecordingTestFiles(HistoryFileResult.Cancelled)
                runComposeUiTest {
                    setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files) { Text("LIVE SESSION") } } } }
                    runOnIdle { history.panel.select(rootEntry) }
                    onNodeWithTag("weather-causal-open").performClick()
                    onNodeWithTag("weather-causal-diagram").assertExists()
                    onNodeWithTag("weather-causal-event-${recipient.id}").performClick()
                    runOnIdle {
                        assertEquals(
                            recipient.id,
                            history.panel.selection
                                .single()
                                .id,
                        )
                    }
                    onNodeWithTag("weather-causal-return").performClick()
                    onNodeWithTag("weather-causal-diagram").assertExists()
                    runOnIdle {
                        assertEquals(
                            root,
                            history.panel.selection
                                .single()
                                .id,
                        )
                    }
                }
            }
        }

    @Test
    fun selectedSearchEventShowsObservedMicrostepsOnDemand() =
        runTest {
            withWeatherSearchMicrosteps { history, search, _ ->
                history.panelVisible.value = true
                val files = RecordingTestFiles(HistoryFileResult.Cancelled)
                runComposeUiTest {
                    setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files) { Text("LIVE SESSION") } } } }
                    runOnIdle { history.panel.select(search) }
                    onNodeWithTag("history-decision-explanation").assertDoesNotExist()
                    onNodeWithTag("history-decision-explanation-toggle").performScrollTo().performClick()
                    onNodeWithTag("history-decision-explanation").assertTextContains(value = "QueryChanged → Debouncing", substring = true)
                }
            }
        }

    @Test fun desktopFileIoHandlesUnicodeBoundsAndFailures() {
        val folder: java.nio.file.Path = Files.createTempDirectory("actron-recording-test")
        try {
            val path: java.nio.file.Path = folder.resolve("Погода.json")
            val bytes = WeatherRecording.export(recordingHistory())
            writeHistoryFile(path, bytes)
            assertContentEquals(bytes, readHistoryFile(path, bytes.size))
            assertFailsWith<IllegalArgumentException> { readHistoryFile(path, bytes.size - 1) }
            assertFails { readHistoryFile(folder.resolve("missing"), 1024) }
            assertFails { writeHistoryFile(folder, bytes) }
            // A fixture is emitted only when explicitly requested for manual native dialog testing.
            val fixture: String = System.getProperty("actron.recording.fixture", "")
            if (fixture.isNotEmpty()) {
                writeHistoryFile(
                    java.nio.file.Path
                        .of(fixture),
                    bytes,
                )
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
