package actron.example.weather.app.debug

import actron.example.weather.recordingHistory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class DeveloperWeatherWindowTest {
    @Test
    fun redactedLoopbackFrameOpensAnInspectableReadOnlyGraph() =
        runComposeUiTest {
            val snapshot = WeatherRecording.snapshot(recordingHistory())
            val bytes = WeatherRecording.prepareShare(snapshot).bytes()
            assertFalse(bytes.decodeToString().contains("Москва"))
            setContent { MaterialTheme { Box(Modifier.size(1300.dp, 1000.dp)) { DeveloperWeatherWindow() } } }
            onNodeWithTag("developer-weather-pairing").assertDoesNotExist()
            onNodeWithTag("history-panel").assertDoesNotExist()
            onNodeWithText("Receive one snapshot").performClick()
            val pairing =
                onNodeWithTag("developer-weather-pairing")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .single()
                    .text
            writeFixture(pairing, bytes)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("history-panel").fetchSemanticsNodes().isNotEmpty() }

            onNodeWithTag("developer-weather-pairing").assertDoesNotExist()
            onNodeWithTag("history-live").assertDoesNotExist()
            onNodeWithTag("history-continue").assertDoesNotExist()
            onNodeWithText("Москва", substring = true).assertDoesNotExist()
            onNodeWithTag("history-entry-2").performClick()
            onNodeWithTag("history-graph-tab").performClick()
            onNodeWithTag("machine-graph").assertExists()
            onNodeWithText("Close recording").performClick()
            onNodeWithTag("history-panel").assertDoesNotExist()
        }

    private fun writeFixture(
        pairing: String,
        bytes: ByteArray,
    ) {
        val fields = pairing.split(':')
        check(fields.size == 3 && fields[0] == "aw1")
        val port = fields[1].toInt()
        val proof = Base64.UrlSafe.decode("${fields[2]}=")
        Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { socket ->
            DataOutputStream(socket.getOutputStream()).use {
                it.write(proof)
                it.writeInt(bytes.size)
                it.write(bytes)
            }
        }
    }
}
