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
class ProtectedOfflineWeatherDemoWindowTest {
    @Test
    fun explicitConsentAndReconnectUseTheSameSyntheticSearchOverLoopback() =
        runComposeUiTest {
            setContent { MaterialTheme { ProtectedOfflineWeatherDemoWindow() } }
            onNodeWithText("Start protected demo").performClick()
            onNodeWithText("Start QA typed recording").assertDoesNotExist()
            onNodeWithText("Preview typed recording").assertDoesNotExist()
            onNodeWithText("Request protected viewer").performClick()
            waitUntil(timeoutMillis = 45_000) {
                onAllNodesWithText("Allow protected viewer").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("protected-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Run synthetic search").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Requests: 1").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("protected-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Cancel request").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Request protected viewer").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Request protected viewer").performClick()
            waitUntil(timeoutMillis = 45_000) {
                onAllNodesWithText("Allow protected viewer").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("protected-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Allow protected viewer").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Loading · skipped: 0").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Detach viewer").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Request protected viewer").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Request protected viewer").performClick()
            waitUntil(timeoutMillis = 45_000) {
                onAllNodesWithText("Allow protected viewer").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("protected-weather-viewer").assertTextEquals("Disconnected")
            onNodeWithText("Allow protected viewer").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Loading · skipped: 0").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Complete fake response").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Success · skipped: 0").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Requests: 1").assertExists()
            onNodeWithText("Stop demo").performClick()
            onNodeWithTag("protected-weather-viewer").assertDoesNotExist()
        }
}
