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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class DeveloperWeatherIosHandoffTest {
    @Test
    fun simulatorSendsThePreparedV19RetryRecordingToTheActualDesktopViewer() = verifyIosWeatherHandoff("actron-weather-handoff.fixture", launchFixture = ::launchFixture)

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
        simctl("launch", simulator, WEATHER_IOS_TEST_APP, "--actron-weather-loopback-fixture", port.toString())
    }
}

@OptIn(ExperimentalTestApi::class)
internal fun verifyIosWeatherHandoff(
    fixtureName: String,
    testTimeout: Duration = 60.seconds,
    awaitFixtureHost: (simulator: String, fixture: File) -> File = { _, fixture -> fixture },
    launchFixture: (simulator: String, fixture: File, pairing: String, bytes: ByteArray) -> Unit,
) {
    val simulator = System.getenv("ACTRON_WEATHER_E2E_SIMULATOR").orEmpty()
    if (simulator.isEmpty()) return
    check(UUID.fromString(simulator).toString().equals(simulator, ignoreCase = true))
    val original = iosWeatherFixture(simulator, fixtureName)
    check(!original.exists()) { "Use a fresh disposable simulator" }

    val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
    val raw = searchRecording(witness.trace)
    val prepared = WeatherRecording.prepareShare(raw).bytes()
    val expected = WeatherRecording.import(prepared)
    val retry = expected.entries.first { witness.edge.index in it.snapshot.hits }
    val presented = mutableListOf<ImportedWeatherRecording>()
    runComposeUiTest(testTimeout = testTimeout) {
        setContent {
            MaterialTheme {
                Box(Modifier.size(1300.dp, 1000.dp)) {
                    DeveloperWeatherWindow { presented += it }
                }
            }
        }
        val fixture = withContext(Dispatchers.IO) { awaitFixtureHost(simulator, original) }
        check(!fixture.exists()) { "Use a fresh disposable simulator" }
        val grantStarted = TimeSource.Monotonic.markNow()
        onNodeWithText("Receive one snapshot").performClick()
        val pairing =
            onNodeWithTag("developer-weather-pairing")
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .single()
                .text
        try {
            withContext(Dispatchers.IO) { launchFixture(simulator, fixture, pairing, prepared) }
            println("The fixture driver finished ${grantStarted.elapsedNow().inWholeMilliseconds} ms after starting receive")
            val rejected = onAllNodesWithText("No redacted recording received.")
            waitUntil(timeoutMillis = 15_000) {
                onAllNodesWithTag("history-panel").fetchSemanticsNodes().isNotEmpty() ||
                    rejected.fetchSemanticsNodes().isNotEmpty()
            }
            check(rejected.fetchSemanticsNodes().isEmpty()) { "Desktop did not admit the synthetic recording" }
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

internal fun iosWeatherFixture(
    simulator: String,
    fixtureName: String,
): File {
    val sandbox = File(simctl("get_app_container", simulator, WEATHER_IOS_TEST_APP, "data").trim())
    val fixture = sandbox.resolve("tmp/$fixtureName")
    check(sandbox.isAbsolute && fixture.parentFile.isDirectory) { "Expected a disposable Simulator app container" }
    return fixture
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

private const val WEATHER_IOS_TEST_APP = "actron.example.weather"
