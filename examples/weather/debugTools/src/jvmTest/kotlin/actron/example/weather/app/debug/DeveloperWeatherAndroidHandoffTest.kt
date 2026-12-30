package actron.example.weather.app.debug

import actron.example.weather.RetrySearchResult
import actron.example.weather.findCitySearchRetry
import actron.example.weather.searchRecording
import actron.timetravel.compose.HistoryGraph
import actron.timetravel.compose.HistoryGraphCoverage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DeveloperWeatherAndroidHandoffTest {
    @Test
    fun emulatorPickerSendsTheV19RetryRecordingToTheActualDesktopViewer() {
        if (System.getenv("ACTRON_WEATHER_USB_E2E").orEmpty() != "1") return
        val serial = adb("get-serialno").trim()
        check(Regex("emulator-[0-9]+").matches(serial)) { "Use one disposable emulator" }
        check(adb("-s", serial, "shell", "getprop", "ro.kernel.qemu").trim() == "1")
        val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
        val raw = searchRecording(witness.trace)
        val expected = WeatherRecording.import(WeatherRecording.prepareShare(raw).bytes())
        val fixture = Base64.Default.encode(WeatherRecording.codec.encode(raw))
        check(fixture.length in 1..32_000) { "Synthetic fixture exceeds the test argument bound" }
        val retry = expected.entries.first { witness.edge.index in it.snapshot.hits }
        val presented = mutableListOf<ImportedWeatherRecording>()

        runComposeUiTest {
            setContent {
                MaterialTheme {
                    Box(Modifier.size(1300.dp, 1000.dp)) {
                        DeveloperWeatherWindow { presented += it }
                    }
                }
            }
            onNodeWithText("Receive one snapshot").performClick()
            val pairing =
                onNodeWithTag("developer-weather-pairing")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .single()
                    .text
            receiveFromEmulator(serial, pairing, fixture)
            runOnIdle { assertEquals(expected, presented.single().recording) }
            onNodeWithTag("history-live").assertDoesNotExist()
            onNodeWithTag("history-continue").assertDoesNotExist()
            onNodeWithText("Paris", substring = true).assertDoesNotExist()
            onNodeWithText("Synthetic offline loss", substring = true).assertDoesNotExist()
            val retryTag = "history-entry-${retry.id}"
            onNodeWithTag("history-events").performScrollToNode(hasTestTag(retryTag))
            onNodeWithTag(retryTag).performClick()
            onNodeWithTag("history-graph-tab").performClick()
            onNodeWithTag("machine-graph").assertExists()
            runOnIdle {
                val selected =
                    presented
                        .single()
                        .panel.selection
                        .single()
                val graph = assertIs<HistoryGraph.Machine>(WeatherRecording.graph(selected))
                val coverage = assertIs<HistoryGraphCoverage.Recorded>(graph.coverage)
                assertEquals(retry.id, selected.id)
                assertTrue(witness.edge in coverage.hits)
            }
        }
        println("Weather emulator handoff opened the exact redacted Retry graph")
    }

    private suspend fun ComposeUiTest.receiveFromEmulator(
        serial: String,
        pairing: String,
        fixture: String,
    ) {
        val tunnel = "tcp:${pairing.split(':')[1].toInt()}"
        adb("-s", serial, "reverse", "--no-rebind", tunnel, tunnel)
        try {
            withContext(Dispatchers.IO) { driveEmulator(serial, pairing, fixture) }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag("history-panel").fetchSemanticsNodes().isNotEmpty() ||
                    onAllNodesWithText("No redacted recording received.").fetchSemanticsNodes().isNotEmpty()
            }
            for (reason in RemoteWeatherFrame.Rejected.entries) {
                onNodeWithTag("developer-weather-rejected-${reason.name}").assertDoesNotExist()
            }
            onNodeWithText("No redacted recording received.").assertDoesNotExist()
        } finally {
            // A local write is not receipt. Keep the emulator mapping through the viewer's observation.
            adb("-s", serial, "reverse", "--remove", tunnel)
        }
    }

    private fun driveEmulator(
        serial: String,
        pairing: String,
        fixture: String,
    ) {
        val result =
            adb(
                "-s",
                serial,
                "shell",
                "am",
                "instrument",
                "-w",
                "-r",
                "-e",
                "class",
                "actron.example.weather.android.RecordingFilesTest#sendsImportedRedactedCopyToThePairedDesktop",
                "-e",
                "actronUsbE2e",
                "true",
                "-e",
                "actronUsbPairing",
                pairing,
                "-e",
                "actronUsbFixture",
                fixture,
                "actron.example.weather.test/androidx.test.runner.AndroidJUnitRunner",
            )
        check("actronUsbResult=confirmed-write" in result && "INSTRUMENTATION_CODE: -1" in result && "FAILURES!!!" !in result) {
            val stages = listOf("fixture-created", "file-imported", "preview-open", "pairing-entered", "send-clicked")
            val last = stages.lastOrNull { "actronUsbStage=$it" in result }.orEmpty()
            "Android instrumentation did not confirm the real picker and explicit write; last safe stage: $last"
        }
    }

    /** Do not echo test arguments, ephemeral pairing material, or device hierarchies. */
    private fun adb(vararg args: String): String {
        val log: File = File.createTempFile("weather-usb-adb", ".log")
        try {
            val process: Process = ProcessBuilder(listOf("adb") + args).redirectErrorStream(true).redirectOutput(log).start()
            if (!process.waitFor(75, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("ADB command timed out")
            }
            val output = log.readText()
            check(process.exitValue() == 0) {
                val reason =
                    when {
                        "Unable to find instrumentation info" in output -> "test runner is not installed"
                        "INSTRUMENTATION_FAILED" in output -> "instrumentation failed to start"
                        "SecurityException" in output -> "the emulator denied instrumentation"
                        else -> "no recognized runner diagnostic"
                    }
                "ADB command failed (exit ${process.exitValue()}): $reason"
            }
            return output
        } finally {
            log.delete()
        }
    }
}
