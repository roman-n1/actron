package actron.example.weather.android

import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class ForecastFaultLabUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensTheLiveInspectorSandboxAndResetsTheNextCommandRule() {
        compose.onNodeWithTag("forecast-fault-open").assertDoesNotExist()
        compose.onNodeWithTag("debug-settings").performClick()
        compose.onNodeWithTag("debug-panel-switch").performClick()
        compose.onNodeWithTag("debug-settings-done").performClick()
        compose.onNodeWithTag("forecast-fault-open").performClick()
        compose.onNodeWithText("Forecast fault lab (sandbox)").assertExists()
        compose.onNodeWithText("Simulate offline").performClick()
        compose.onNodeWithTag("forecast-fault-rule").assertTextContains("Offline", substring = true)
        compose.onNodeWithText("Reset rule for next load").performClick()
        compose.onNodeWithTag("forecast-fault-rule").assertTextContains("Normal read", substring = true)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Forecast fault lab (sandbox)").assertDoesNotExist()
    }
}
