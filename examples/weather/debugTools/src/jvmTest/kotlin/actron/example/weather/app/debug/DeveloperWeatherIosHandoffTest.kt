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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DeveloperWeatherIosHandoffTest {
    @Test
    fun simulatorSendsThePreparedV19RetryRecordingToTheActualDesktopViewer() {
        val simulator = System.getenv("ACTRON_WEATHER_E2E_SIMULATOR").orEmpty()
        if (simulator.isEmpty()) return
        check(UUID.fromString(simulator).toString().equals(simulator, ignoreCase = true))
        val sandbox = File(simctl("get_app_container", simulator, APP, "data").trim())
        val fixture = sandbox.resolve("tmp/actron-weather-handoff.fixture")
        check(sandbox.isAbsolute && fixture.parentFile.isDirectory && !fixture.exists()) { "Use a fresh disposable simulator" }

        val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
        val raw = searchRecording(witness.trace)
        val prepared = WeatherRecording.prepareShare(raw).bytes()
        val expected = WeatherRecording.import(prepared)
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
            try {
                withContext(Dispatchers.IO) { launchFixture(simulator, fixture, pairing, prepared) }
                waitUntil(timeoutMillis = 15_000) {
                    onAllNodesWithTag("history-panel").fetchSemanticsNodes().isNotEmpty()
                }
                check(!fixture.exists()) { "The simulator did not consume the fixture" }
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
            } finally {
                Files.deleteIfExists(fixture.toPath())
            }
        }
        println("Weather iOS Simulator handoff opened the exact redacted Retry graph read-only")
    }

    private fun launchFixture(
        simulator: String,
        fixture: File,
        pairing: String,
        bytes: ByteArray,
    ) {
        val parts = pairing.split(':')
        check(parts.size == 3 && parts[0] == "aw1") { "Expected a local Weather pairing" }
        val port = parts[1].toInt()
        check(port in 1..65535)
        val proof = Base64.UrlSafe.decode("${parts[2]}=")
        check(proof.size == REMOTE_WEATHER_PROOF_BYTES && bytes.size in 1..MAX_REMOTE_WEATHER_BYTES)
        val path: Path = fixture.toPath()
        val mode: FileAttribute<Set<PosixFilePermission>> =
            PosixFilePermissions.asFileAttribute(checkNotNull(PosixFilePermissions.fromString("rw-------")))
        Files.newByteChannel(path, setOf(CREATE_NEW, WRITE), mode).use { channel: SeekableByteChannel ->
            val input: ByteBuffer = ByteBuffer.wrap(proof + bytes)
            while (input.hasRemaining()) {
                channel.write(input)
            }
        }
        simctl("launch", simulator, APP, "--actron-weather-loopback-fixture", port.toString())
    }

    // Only the synthetic fixture file carries the ephemeral proof; simctl args/logs never do.
    private fun simctl(vararg args: String): String {
        val log: File = File.createTempFile("weather-ios-simctl", ".log")
        try {
            val command: Process =
                ProcessBuilder(listOf("xcrun", "simctl") + args)
                    .redirectErrorStream(true)
                    .redirectOutput(log)
                    .start()
            if (!command.waitFor(30, TimeUnit.SECONDS)) {
                command.destroyForcibly()
                error("simctl timed out")
            }
            check(command.exitValue() == 0) { "simctl failed (exit ${command.exitValue()})" }
            return log.readText()
        } finally {
            log.delete()
        }
    }

    private companion object {
        const val APP = "actron.example.weather"
    }
}
