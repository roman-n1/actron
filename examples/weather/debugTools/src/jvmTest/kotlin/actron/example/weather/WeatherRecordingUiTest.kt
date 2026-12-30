package actron.example.weather

import actron.example.weather.app.debug.HistoryFileResult
import actron.example.weather.app.debug.WeatherDebugLayout
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingViewer
import actron.example.weather.app.debug.WeatherShareLevel
import actron.example.weather.app.debug.readHistoryFile
import actron.example.weather.app.debug.writeHistoryFile
import actron.example.weather.app.theme.WeatherTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class WeatherRecordingUiTest {
    @Test
    fun aliasedPrivacyPreviewSavesAndReopensTheActualFaultyScreenWithoutAnEmptyState() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val viewer = WeatherRecordingViewer()
            val source = faultyWeatherPrivacyRecording()
            val files = RecordingTestFiles(HistoryFileResult.Opened("faulty.json", WeatherRecording.codec.encode(source)))
            viewer.open(files)
            setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files, viewer = viewer) { Text("LIVE SESSION") } } } }
            onNodeWithTag("recording-save").performClick()
            onNodeWithTag("recording-privacy-level").performClick()
            onNodeWithTag("recording-privacy-CityAliases").performClick()
            onNodeWithTag("recording-share-preview").assertExists()
            runOnIdle { assertTrue(files.saved.isEmpty()) }
            onNodeWithTag("recording-share-confirm").performClick()
            runOnIdle {
                val text = files.saved.decodeToString()
                assertFalse(PRIVATE_ALPHA in text)
                assertFalse(PRIVATE_BETA in text)
                assertFalse(PRIVATE_TOKEN in text)
                files.next = HistoryFileResult.Opened("confirmed.json", files.saved.copyOf())
            }
            onNodeWithTag("recording-open").performClick()

            fun selectFrame(id: Int) {
                val tag = "history-entry-$id"
                onNodeWithTag("history-events").performScrollToNode(hasTestTag(tag))
                onNodeWithTag(tag).performClick()
            }
            selectFrame(1)
            onNodeWithTag("city-search-loading").assertExists()
            onNodeWithTag("city-search").assertTextContains("City A")
            selectFrame(2)
            onNodeWithTag("city-search-loading").assertExists()
            onNodeWithTag("city-search").assertTextContains("City B")
            selectFrame(3)
            onNodeWithTag("city-search").assertTextContains("City B")
            onAllNodesWithTag("city-City A").assertCountEquals(2)
            onNodeWithTag("city-City B").assertIsNotEnabled()
            onNodeWithTag("city-search-empty").assertDoesNotExist()
            selectFrame(4)
            onNodeWithTag("city-search-empty").assertExists()
            selectFrame(5)
            onNodeWithText("Could not load cities. Try again.").assertExists()
            onNodeWithText("Retry").assertIsNotEnabled()
            selectFrame(6)
            onNodeWithTag("city-search-loading").assertExists()
            onNodeWithTag("city-search").assertTextContains("City A")
            selectFrame(7)
            onNodeWithTag("weather-city").assertTextContains("City A", substring = true)
            onNodeWithTag("history-graph-tab").performClick()
            onNodeWithTag("machine-graph").assertExists()
            onNodeWithTag("history-continue").assertDoesNotExist()
            onNodeWithTag("history-live").assertDoesNotExist()
            runOnIdle { assertEquals(2, history.timeline.entries.value.size) }
        }

    @Test
    fun eachNonAliasPrivacyChoiceIsConfirmedAndRenderedInTheActualViewer() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val viewer = WeatherRecordingViewer()
            val rawBytes = WeatherRecording.codec.encode(faultyWeatherPrivacyRecording())
            val files = RecordingTestFiles(HistoryFileResult.Opened("raw.json", rawBytes))
            setContent { WeatherTheme { Box(Modifier.size(1300.dp, 1000.dp)) { WeatherDebugLayout(history, files = files, viewer = viewer) { Text("LIVE SESSION") } } } }
            for (level in listOf(WeatherShareLevel.Strict, WeatherShareLevel.HiddenCities, WeatherShareLevel.RetainCityNames)) {
                runOnIdle {
                    files.next = HistoryFileResult.Opened("raw.json", rawBytes)
                    files.saved = byteArrayOf()
                }
                onNodeWithTag("recording-open").performClick()
                onNodeWithTag("recording-save").performClick()
                if (level != WeatherShareLevel.Strict) {
                    onNodeWithTag("recording-privacy-level").performClick()
                    onNodeWithTag("recording-privacy-${level.name}").performClick()
                }
                onNodeWithTag("recording-share-preview").assertExists()
                runOnIdle { assertTrue(files.saved.isEmpty()) }
                onNodeWithTag("recording-share-confirm").performClick()
                runOnIdle {
                    val text = files.saved.decodeToString()
                    assertEquals(level == WeatherShareLevel.RetainCityNames, PRIVATE_ALPHA in text)
                    assertFalse(PRIVATE_TOKEN in text)
                    files.next = HistoryFileResult.Opened("confirmed.json", files.saved.copyOf())
                }
                onNodeWithTag("recording-open").performClick()
                if (level == WeatherShareLevel.Strict) {
                    onNodeWithTag("history-events").performScrollToNode(hasTestTag("history-entry-1"))
                    onNodeWithTag("history-entry-1").performClick()
                    onNodeWithTag("city-search-loading").assertExists()
                    onNodeWithTag("city-search-redacted").assertDoesNotExist()
                    onNodeWithTag("history-events").performScrollToNode(hasTestTag("history-entry-5"))
                    onNodeWithTag("history-entry-5").performClick()
                    onNodeWithText("Could not load cities. Try again.").assertExists()
                    onNodeWithTag("city-search-redacted").assertDoesNotExist()
                }
                onNodeWithTag("history-events").performScrollToNode(hasTestTag("history-entry-3"))
                onNodeWithTag("history-entry-3").performClick()
                when (level) {
                    WeatherShareLevel.Strict -> {
                        onNodeWithTag("city-search-redacted").assertExists()
                        onNodeWithTag("city-search-empty").assertDoesNotExist()
                    }

                    WeatherShareLevel.HiddenCities -> {
                        onAllNodesWithTag("city-Hidden city").assertCountEquals(3)
                        onNodeWithTag("city-search-empty").assertDoesNotExist()
                    }

                    WeatherShareLevel.RetainCityNames -> {
                        onAllNodesWithTag("city-$PRIVATE_ALPHA").assertCountEquals(2)
                        onNodeWithTag("city-$PRIVATE_BETA").assertIsNotEnabled()
                        onNodeWithTag("city-search-empty").assertDoesNotExist()
                    }

                    WeatherShareLevel.CityAliases -> {
                        error("Covered by the separate alias test")
                    }
                }
                onNodeWithTag("history-continue").assertDoesNotExist()
                onNodeWithTag("history-live").assertDoesNotExist()
            }
        }

    @Test
    fun privacyPickerDismissalDoesNotConfirmOrChangeThePreview() =
        runComposeUiTest {
            val history = recordingHistory()
            history.panelVisible.value = true
            val viewer = WeatherRecordingViewer()
            val files = RecordingTestFiles(HistoryFileResult.Cancelled)
            viewer.prepareShare(history)
            setContent { WeatherTheme { WeatherDebugLayout(history, files = files, viewer = viewer) { Text("LIVE SESSION") } } }
            onNodeWithTag("recording-privacy-level").assertTextContains("Strict redaction")
            onNodeWithTag("recording-privacy-level").performClick()
            onNodeWithTag("recording-privacy-CityAliases").assertExists()
            onNodeWithText("Redacted diagnostic copy").performTouchInput { click() }
            onNodeWithTag("recording-privacy-CityAliases").assertDoesNotExist()
            onNodeWithTag("recording-privacy-level").assertTextContains("Strict redaction")
            onNodeWithTag("recording-privacy-level").performClick()
            onNodeWithTag("recording-privacy-RetainCityNames").performClick()
            onNodeWithTag("recording-privacy-level").assertTextContains("Retain city names")
            onNodeWithText("Confirm only if disclosure is permitted.", substring = true).assertExists()
            runOnIdle { assertTrue(files.saved.isEmpty()) }
        }

    @Test
    fun compactPreviewReservesSpaceForProtectedShareControls() =
        runDesktopComposeUiTest(width = 420, height = 520) {
            val history = recordingHistory()
            history.panelVisible.value = true
            val files = RecordingTestFiles(HistoryFileResult.Cancelled)
            val viewer = WeatherRecordingViewer()
            viewer.prepareShare(history)
            setContent {
                WeatherTheme {
                    WeatherDebugLayout(history, files = files, viewer = viewer, shareExtra = {
                        OutlinedTextField("Synthetic pairing", {}, modifier = Modifier.testTag("compact-pairing"), singleLine = true)
                        TextButton({}, Modifier.testTag("compact-send")) { Text("Send") }
                    }) { Text("LIVE SESSION") }
                }
            }
            onNodeWithTag("recording-privacy-level").assertIsDisplayed()
            onNodeWithTag("compact-pairing").assertIsDisplayed()
            onNodeWithTag("compact-send").assertIsDisplayed()
            onNodeWithTag("recording-share-confirm").assertIsDisplayed()
            onNodeWithTag("recording-privacy-level").performClick()
            onNodeWithTag("recording-privacy-CityAliases").performClick()
            onNodeWithTag("compact-pairing").assertDoesNotExist()
            onNodeWithTag("compact-send").assertDoesNotExist()
            onNodeWithTag("recording-share-confirm").assertIsDisplayed()
        }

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
