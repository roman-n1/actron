package actron.example.weather.app.debug

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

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
        // XCTest startup is wall-clock time, separate from the receiver grant and UI assertion limits.
        verifyIosWeatherHandoff("actron-weather-preview-loopback.fixture", testTimeout = 5.minutes) { simulator, fixture, pairing, bytes ->
            writeFixture(fixture, pairing, bytes)
            tapPreview(simulator, runner, evidence)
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
        Files.newByteChannel(fixture.toPath(), setOf(CREATE_NEW, WRITE), mode).use { channel: SeekableByteChannel ->
            val input: ByteBuffer = ByteBuffer.wrap(data)
            while (input.hasRemaining()) channel.write(input)
        }
    }

    private fun tapPreview(
        simulator: String,
        runner: File,
        evidence: File,
    ) {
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
        if (!command.waitFor(4, TimeUnit.MINUTES)) {
            command.destroyForcibly()
            error("XCTest Simulator runner timed out")
        }
        check(command.exitValue() == 0) { "XCTest Simulator runner failed with exit ${command.exitValue()}" }
    }
}
