package actron.example.weather.app.debug

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class OfflineWeatherDemoWindowTest {
    @Test
    fun viewerReattachesWithoutRestartingTheSyntheticSearch() =
        runComposeUiTest {
            setContent { MaterialTheme { OfflineWeatherDemoWindow() } }
            onNodeWithText("Start demo").performClick()
            onNodeWithText("Read-only viewer · latest observed phase").assertExists()
            onNodeWithText("Request viewer").performClick()
            onNodeWithText("Allow viewer").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Idle · skipped: 0").fetchSemanticsNodes().isNotEmpty() }

            onNodeWithText("Detach viewer").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Run synthetic search").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Requests: 1").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Request viewer").performClick()
            onNodeWithText("Allow viewer").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Loading · skipped: 0")
            onNodeWithText("Complete fake response").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Success · skipped: 0").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Requests: 1").assertExists()
            onNodeWithTag("developer-weather-pairing").assertDoesNotExist()
            onNodeWithTag("history-continue").assertDoesNotExist()

            onNodeWithText("Stop demo").performClick()
            onNodeWithTag("offline-weather-viewer").assertDoesNotExist()
        }

    @Test
    fun pendingAndCancelledViewerReceivesNoStatusUntilExplicitlyAllowed() =
        runComposeUiTest {
            setContent { MaterialTheme { OfflineWeatherDemoWindow() } }
            onNodeWithText("Start demo").performClick()
            onNodeWithText("Request viewer").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")

            onNodeWithText("Run synthetic search").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Requests: 1").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Cancel request").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Allow viewer").assertDoesNotExist()

            onNodeWithText("Request viewer").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Allow viewer").performClick()
            onNodeWithTag("offline-weather-viewer").assertTextEquals("Loading · skipped: 0")
            onNodeWithText("Complete fake response").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Success · skipped: 0").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Requests: 1").assertExists()
        }
}
