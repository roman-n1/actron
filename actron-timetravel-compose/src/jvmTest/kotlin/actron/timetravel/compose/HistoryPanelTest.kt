package actron.timetravel.compose

import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryTimeline
import actron.timetravel.StateField
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class HistoryPanelTest {
    @Test
    fun actionPayloadPreviewAndContinueAreExplicit() =
        runComposeUiTest {
            val timeline = HistoryTimeline<String>()
            val machine = timeline.machine("Search")
            val details =
                HistoryDetails(
                    "QueryChanged(query=Paris)",
                    "Action",
                    "Handled",
                    listOf(StateField("active", "Idle"), StateField("query", "")),
                    listOf(StateField("active", "Debouncing"), StateField("query", "Paris")),
                )
            timeline.append(machine, 0, details, "Paris")
            timeline.append(timeline.machine("Weather"), 0, details.copy(input = "Refresh"), "Weather snapshot")
            val state = HistoryPanelState<String>()
            val continued = mutableListOf<String>()
            setContent {
                MaterialTheme {
                    HistoryPanel(timeline, state, {
                        continued += it.snapshot
                        timeline.append(timeline.machine("Restored search", stableId = "Search"), 1, details, "Resumed")
                    }, Modifier.fillMaxSize())
                }
            }
            onNodeWithTag("history-machine-filter").performClick()
            onNodeWithText("Search").performClick()
            onNodeWithTag("history-entry-2").assertDoesNotExist()
            onNodeWithTag("history-entry-1").performClick()
            onNodeWithTag("history-selected-input").assertTextEquals("QueryChanged(query=Paris)")
            runOnIdle { assertEquals("Paris", state.preview.single().snapshot) }
            onNodeWithTag("history-mode-history").assertIsSelected()
            onNodeWithTag("history-live").performClick().assertIsSelected()
            runOnIdle {
                assertEquals(emptyList(), state.preview)
                assertEquals(2, timeline.entries.value.size)
            }
            onNodeWithTag("history-continue").assertIsNotEnabled()
            onNodeWithTag("history-mode-history").performClick().assertIsSelected()
            runOnIdle { assertEquals("Paris", state.preview.single().snapshot) }
            onNodeWithTag("history-transition").assertExists()
            onNodeWithTag("history-continue").assertIsEnabled().performClick()
            runOnIdle {
                assertEquals(listOf("Paris"), continued)
                assertEquals(listOf("Paris", "Resumed"), timeline.entries.value.map { it.snapshot })
                assertEquals(emptyList(), state.preview)
                assertEquals(emptyList(), state.selection)
            }
            onNodeWithTag("history-entry-3").assertExists()
        }

    @Test
    fun filteringKeepsPreviewAndCanRevealTheSelectedEvent() =
        runComposeUiTest {
            val timeline = HistoryTimeline<String>()
            val details = HistoryDetails("Load", "Action", "Handled", emptyList(), emptyList())
            timeline.append(timeline.machine("Search"), 0, details, "Search snapshot")
            timeline.append(timeline.machine("Weather"), 0, details, "Weather snapshot")
            val state = HistoryPanelState<String>()
            setContent { MaterialTheme { HistoryPanel(timeline, state, {}, Modifier.fillMaxSize()) } }
            onNodeWithTag("history-entry-2").performClick()
            onNodeWithTag("history-machine-filter").performClick()
            onNodeWithText("Search").performClick()
            onNodeWithTag("history-selected-input").assertExists()
            onNodeWithTag("history-selection-status").assertExists()
            runOnIdle {
                assertEquals("Weather snapshot", state.selection.single().snapshot)
                assertEquals("Weather snapshot", state.preview.single().snapshot)
            }
            onNodeWithTag("history-entry-2").assertDoesNotExist()
            onNodeWithTag("history-previous").performClick()
            runOnIdle { assertEquals("Search snapshot", state.preview.single().snapshot) }
            onNodeWithTag("history-search").performTextInput("#2")
            onNodeWithTag("history-entry-1").assertDoesNotExist()
            onNodeWithTag("history-entry-2").assertDoesNotExist()
            onNodeWithTag("history-reveal-selection").performClick()
            onNodeWithTag("history-entry-1").assertExists()
            onNodeWithTag("history-entry-2").assertExists()
            onNodeWithTag("history-selection-status").assertDoesNotExist()
            runOnIdle { assertEquals("Search snapshot", state.preview.single().snapshot) }
        }

    @Test
    fun filterGroupsLifetimesByStableIdRatherThanDisplayName() =
        runComposeUiTest {
            val timeline = HistoryTimeline<String>()
            val details = HistoryDetails("Load", "Action", "Handled", emptyList(), emptyList())
            timeline.append(timeline.machine("Weather", stableId = "weather"), 0, details, "old")
            timeline.append(timeline.machine("Renamed weather", stableId = "weather"), 1, details, "new")
            timeline.append(timeline.machine("Search", stableId = "search"), 1, details, "search")
            val state = HistoryPanelState<String>()
            setContent { MaterialTheme { HistoryPanel(timeline, state, {}, Modifier.fillMaxSize()) } }
            onNodeWithTag("history-machine-filter").performClick()
            onNodeWithText("Renamed weather").assertDoesNotExist()
            onNodeWithText("Weather", useUnmergedTree = true).performClick()
            onNodeWithTag("history-entry-1").assertExists()
            onNodeWithTag("history-entry-2").assertExists()
            onNodeWithTag("history-entry-3").assertDoesNotExist()
            onNodeWithTag("history-mode-history").performClick()
            runOnIdle { assertEquals("new", state.preview.single().snapshot) }
        }

    @Test
    fun longPayloadIsExpandableAndRawTypesRemainAvailable() =
        runComposeUiTest {
            val payload = "Loaded(values=" + "sample,".repeat(40) + ")"
            val timeline = HistoryTimeline<String>()
            val rawType = "actron.example.weather.RequestState.Success"
            val details = HistoryDetails(payload, "Action", "Handled", emptyList(), listOf(StateField("current.type", rawType)))
            timeline.append(timeline.machine("Weather"), 0, details, "snapshot")
            val state = HistoryPanelState<String>()
            setContent { MaterialTheme { HistoryPanel(timeline, state, {}, Modifier.fillMaxSize()) } }
            onNodeWithTag("history-entry-1").performClick()
            onNodeWithTag("history-selected-input").assertTextEquals("Loaded")
            onNodeWithText("RequestState.Success").assertExists()
            onNodeWithTag("history-action-payload").performClick()
            onNodeWithTag("history-selected-input").assertTextEquals(payload)
            onNodeWithTag("history-action-payload").performClick()
            onNodeWithTag("history-selected-input").assertTextEquals("Loaded")
            onNodeWithText(historyLabelFullState()).performClick()
            onNodeWithText(rawType).assertExists()
        }

    private fun historyLabelFullState(): String = expectedHistoryText(text = HistoryText.FullState, language = Locale.getDefault().language)

    @Test
    fun timeUsesDeviceLocaleAndTimeZone() {
        val originalLocale: Locale = Locale.getDefault()
        val originalZone: TimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Novosibirsk"))
            for ((locale, label) in listOf<Pair<Locale, String>>(Locale.US to "Recorded", Locale.forLanguageTag("ru-RU") to "Записано")) {
                Locale.setDefault(locale)
                for (fraction in listOf("345", "007", "000")) {
                    val instant = Instant.parse("2026-10-18T13:01:02.${fraction}Z")
                    val localTime: String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(instant.toEpochMilliseconds()))
                    val expected = "$label: ${localTime.replace(":02", ":02.$fraction")}"
                    runComposeUiTest {
                        setContent { Text(formatHistoryTime(instant), Modifier.testTag("formatted-time")) }
                        onNodeWithTag("formatted-time").assertTextEquals(expected)
                    }
                }
            }
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalZone)
        }
    }
}
