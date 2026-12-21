package actron.example.weather.app.debug

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class DeveloperWeatherIosPreviewHandoffTest {
    @Test
    fun confirmedPreviewArrivesInDesktopFromActualSimulatorTap() {
        val xctestrun = System.getenv("ACTRON_WEATHER_E2E_XCTEST_RUN").orEmpty()
        if (xctestrun.isEmpty()) return
        val runner = File(xctestrun)
        val evidence = File(System.getenv("ACTRON_WEATHER_E2E_XCTEST_EVIDENCE").orEmpty())
        check(runner.isAbsolute && runner.isFile && runner.extension == "xctestrun")
        check(evidence.isAbsolute && evidence.isDirectory)
        check(System.getenv("ACTRON_WEATHER_E2E_SIMULATOR").orEmpty().isNotEmpty())
        XCTestPreview(runner, evidence).use { native ->
            verifyIosWeatherHandoff(
                "actron-weather-preview-loopback.fixture",
                testTimeout = 5.minutes,
                awaitFixtureHost = native::startAndAwaitHost,
            ) { _, fixture, pairing, bytes ->
                writeFixture(fixture, pairing, bytes)
                native.awaitResult()
            }
        }
        println("The actual iOS preview tap opened the exact redacted Retry graph read-only on Desktop")
    }

    private fun writeFixture(
        fixture: File,
        pairing: String,
        bytes: ByteArray,
    ) {
        require(bytes.size in 1..MAX_REMOTE_WEATHER_BYTES)
        val json =
            JsonObject(
                mapOf(
                    "pairingCode" to JsonPrimitive(pairing),
                    "recording" to JsonPrimitive(bytes.decodeToString()),
                ),
            ).toString()
        val data = json.encodeToByteArray()
        check(data.size <= 1024 * 1024 + 4096)
        val mode: FileAttribute<Set<PosixFilePermission>> =
            PosixFilePermissions.asFileAttribute(checkNotNull(PosixFilePermissions.fromString("rw-------")))
        val target: Path = fixture.toPath()
        val staging: Path = target.resolveSibling("${fixture.name}.partial")
        try {
            Files.newByteChannel(staging, setOf(CREATE_NEW, WRITE), mode).use { channel: SeekableByteChannel ->
                val input: ByteBuffer = ByteBuffer.wrap(data)
                while (input.hasRemaining()) channel.write(input)
            }
            Files.move(staging, target, ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staging)
        }
    }
}

private class XCTestPreview(
    private val runner: File,
    private val evidence: File,
) : AutoCloseable {
    private sealed interface Run {
        data object NotStarted : Run

        data class Started(
            val process: Process,
        ) : Run
    }

    private var run: Run = Run.NotStarted

    fun startAndAwaitHost(
        simulator: String,
        fixture: File,
    ): File {
        check(!Files.exists(readinessMarker(fixture))) { "Use a fresh disposable simulator" }
        check(run == Run.NotStarted)
        val command: Process =
            ProcessBuilder(
                "xcodebuild",
                "test-without-building",
                "-xctestrun",
                runner.absolutePath,
                "-destination",
                "platform=iOS Simulator,id=$simulator",
                "-parallel-testing-enabled",
                "NO",
                "-only-testing:WeatherRecordingPreviewUITests/RecordingPreviewTests/testExplicitSimulatorSend",
                "-resultBundlePath",
                evidence.resolve("loopback.xcresult").absolutePath,
            ).redirectErrorStream(true)
                .redirectOutput(evidence.resolve("xcodebuild.txt"))
                .start()
        run = Run.Started(command)
        // Start the real grant only after the actual test app is waiting for its synthetic fixture.
        val deadline = TimeSource.Monotonic.markNow() + 120.seconds
        var active = fixture
        var nextRefresh = TimeSource.Monotonic.markNow() + 2.seconds
        while (command.isAlive && !deadline.hasPassedNow()) {
            if (Files.deleteIfExists(readinessMarker(active))) {
                println("The native fixture host is ready; container changed: ${active != fixture}")
                return active
            }
            if (nextRefresh.hasPassedNow()) {
                active = iosWeatherFixture(simulator, fixture.name)
                nextRefresh = TimeSource.Monotonic.markNow() + 2.seconds
            }
            Thread.sleep(100)
        }
        error("The native fixture host did not become ready; container changed: ${active != fixture}; XCTest still running: ${command.isAlive}")
    }

    private fun readinessMarker(fixture: File): Path = fixture.toPath().resolveSibling("actron-weather-preview-loopback.ready")

    fun awaitResult() {
        val current = run
        check(current is Run.Started) { "The native fixture host was not started" }
        val command = current.process
        if (!command.waitFor(2, TimeUnit.MINUTES)) {
            command.destroyForcibly()
            error("XCTest Simulator runner timed out")
        }
        check(command.exitValue() == 0) { "XCTest Simulator runner failed with exit ${command.exitValue()}" }
    }

    override fun close() {
        val current = run
        if (current is Run.Started && current.process.isAlive) current.process.destroyForcibly()
    }
}
