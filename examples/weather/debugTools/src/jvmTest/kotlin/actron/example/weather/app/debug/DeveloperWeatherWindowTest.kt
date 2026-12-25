package actron.example.weather.app.debug

import actron.example.weather.RetrySearchResult
import actron.example.weather.findCitySearchRetry
import actron.example.weather.recordingHistory
import actron.example.weather.searchRecording
import actron.timetravel.compose.HistoryGraph
import actron.timetravel.compose.HistoryGraphCoverage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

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

    @Test
    fun cancellingAnActiveReceiveStopsItsWorkerAndTheWindowCanReceiveAgain() =
        runComposeUiTest {
            val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
            val bytes = WeatherRecording.prepareShare(searchRecording(witness.trace)).bytes()
            val expected = WeatherRecording.import(bytes)
            val retry = expected.entries.first { witness.edge.index in it.snapshot.hits }
            val started = AtomicInteger()
            val stopped = AtomicInteger()
            val opened = mutableListOf<ImportedWeatherRecording>()
            setContent {
                MaterialTheme {
                    Box(Modifier.size(1300.dp, 1000.dp)) {
                        DeveloperWeatherWindow(
                            onWork = { work ->
                                when (work) {
                                    DeveloperWeatherReceiveWork.Started -> started.incrementAndGet()
                                    DeveloperWeatherReceiveWork.Stopped -> stopped.incrementAndGet()
                                }
                            },
                            onOpened = { opened += it },
                        )
                    }
                }
            }
            onNodeWithText("Receive one snapshot").performClick()
            val before =
                onNodeWithTag("developer-weather-pairing")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .single()
                    .text
            waitUntil(timeoutMillis = 5_000) { started.get() == 1 }
            assertEquals(0, stopped.get())

            onNodeWithText("Cancel receive").performClick()
            waitUntil(timeoutMillis = 5_000) { stopped.get() == 1 }
            onNodeWithTag("developer-weather-pairing").assertDoesNotExist()
            onNodeWithTag("history-panel").assertDoesNotExist()
            onNodeWithText("No redacted recording received.").assertDoesNotExist()
            runOnIdle { assertTrue(opened.isEmpty()) }

            onNodeWithText("Receive one snapshot").performClick()
            val after =
                onNodeWithTag("developer-weather-pairing")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .single()
                    .text
            assertTrue(before != after, "Re-arming must use a fresh grant")
            waitUntil(timeoutMillis = 5_000) { started.get() == 2 }
            writeFixture(after, bytes)
            waitUntil(timeoutMillis = 5_000) {
                stopped.get() == 2 && onAllNodesWithTag("history-panel").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("history-live").assertDoesNotExist()
            onNodeWithTag("history-continue").assertDoesNotExist()
            val retryTag = "history-entry-${retry.id}"
            onNodeWithTag("history-events").performScrollToNode(hasTestTag(retryTag))
            onNodeWithTag(retryTag).performClick()
            onNodeWithTag("history-graph-tab").performClick()
            onNodeWithTag("machine-graph").assertExists()
            runOnIdle {
                val imported = opened.single()
                assertEquals(expected, imported.recording)
                val graph = assertIs<HistoryGraph.Machine>(WeatherRecording.graph(imported.panel.selection.single()))
                val coverage = assertIs<HistoryGraphCoverage.Recorded>(graph.coverage)
                assertTrue(witness.edge in coverage.hits)
            }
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
