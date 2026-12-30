package actron.example.weather.app.debug

import actron.developer.session.DisposableReadSessionIdentities
import actron.example.weather.feature.cities.presentation.CitySearchState
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class DeveloperWeatherProtectedAndroidTest {
    @Test
    fun actualAndroidProviderRequiresIndependentOwnerApprovalAcrossTheProtectedTunnel() {
        if (System.getenv("ACTRON_WEATHER_PROTECTED_ANDROID_E2E").orEmpty() != "1") return
        verify(OfflineObservationMode.Phase)
        println("Actual Android CitySearch follows explicit consent over mutually authenticated adb reverse")
    }

    @Test
    fun actualAndroidDisplaySnapshotCarriesRedactedCommittedGraph() {
        if (System.getenv("ACTRON_WEATHER_PROTECTED_ANDROID_E2E").orEmpty() != "1") return
        verify(OfflineObservationMode.Display)
        println("Actual Android CitySearch sends a redacted committed display graph after fresh consent")
    }

    @Test
    fun actualAndroidOwnerUiApprovesEachConnectionAndClosesOnBackground() {
        if (System.getenv("ACTRON_WEATHER_OWNER_UI_E2E").orEmpty() != "1") return
        val serial = adb("get-serialno").trim()
        check(serial.matches(Regex("emulator-[0-9]+"))) { "Use one disposable emulator" }
        check(adb("-s", serial, "shell", "getprop", "ro.kernel.qemu").trim() == "1")
        val owner = EmulatorOwner(serial, "actron-protected-owner")
        owner.run {
            val tls = DisposableReadSessionIdentities.viewerForDevice(owner::provision)
            val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val listener = tls.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
            listener.use {
                listener.needClientAuth = true
                listener.enabledProtocols = arrayOf("TLSv1.3")
                listener.soTimeout = 30_000
                owner.withUiProvider(listener.localPort) { exerciseOwnerUi(listener, owner) }
            }
        }
        println("Actual Android owner UI grants fresh consent and closes the authorized protected connection on background")
    }

    private fun exerciseOwnerUi(
        listener: SSLServerSocket,
        owner: EmulatorOwner,
    ) {
        val mode = OfflineObservationMode.Display
        withViewer(listener) { socket, input, output ->
            requestConsent(socket, input, output, mode)
            owner.signal("host-first")
            assertEquals(0, input.readUnsignedByte(), "Owner canceled through the visible UI")
            assertEquals(-1, input.read())
        }
        withViewer(listener) { socket, input, output ->
            requestConsent(socket, input, output, mode)
            owner.signal("host-consent")
            assertEquals(2, input.readUnsignedByte(), "Owner approved through the visible UI")
            output.writeByte(1)
            assertLoading(assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(input, mode)).observation, mode)
        }
        withViewer(listener) { socket, input, output ->
            requestConsent(socket, input, output, mode)
            owner.signal("host-again")
            assertEquals(2, input.readUnsignedByte(), "Fresh visible approval")
            output.writeByte(1)
            val latest = assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(input, mode))
            assertLoading(latest.observation, mode)
            val view = OfflineWeatherObservationView()
            view.accept(latest)
            owner.signal("host-complete")
            awaitSuccess(input, output, view, mode)
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 0), view.status)
            owner.signal("host-success")
            assertOwnerBackgroundClosed(socket, input, output)
        }
    }

    private fun assertOwnerBackgroundClosed(
        socket: SSLSocket,
        input: DataInputStream,
        output: DataOutputStream,
    ) {
        val deadline = TimeSource.Monotonic.markNow() + 10.seconds
        socket.soTimeout = 2_000
        while (deadline.hasNotPassedNow()) {
            try {
                output.writeByte(1)
                if (ProtectedOfflineWeatherViewer.readObservation(input, OfflineObservationMode.Display) == OfflineObservationPoll.Closed) return
            } catch (_: SocketTimeoutException) {
                // Silence is not a terminal close; require a protocol close, EOF or broken connection.
            } catch (_: java.io.EOFException) {
                return
            } catch (_: java.net.SocketException) {
                return
            }
        }
        error("Backgrounding the owner kept the protected connection alive")
    }

    private fun verify(mode: OfflineObservationMode) {
        val serial = adb("get-serialno").trim()
        check(serial.matches(Regex("emulator-[0-9]+"))) { "Use one disposable emulator" }
        check(adb("-s", serial, "shell", "getprop", "ro.kernel.qemu").trim() == "1")
        val owner = EmulatorOwner(serial, "actron-protected-${UUID.randomUUID().toString().replace("-", "")}")
        owner.run {
            val tls = DisposableReadSessionIdentities.viewerForDevice(owner::provision)
            val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val listener = tls.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
            listener.use {
                listener.needClientAuth = true
                listener.enabledProtocols = arrayOf("TLSv1.3")
                listener.soTimeout = 30_000
                owner.withProvider(listener.localPort, mode) { exercise(listener, owner, mode) }
            }
        }
    }

    private fun exercise(
        listener: SSLServerSocket,
        owner: EmulatorOwner,
        mode: OfflineObservationMode,
    ) {
        withViewer(listener) { _, input, output ->
            output.writeInt(mode.version)
            assertEquals(1, input.readUnsignedByte(), "Pending")
            assertEquals(0, input.readUnsignedByte(), "Denied without owner approval")
            assertEquals(-1, input.read())
        }
        withViewer(listener) { socket, input, output ->
            requestConsent(socket, input, output, mode)
            owner.signal("allow")
            assertEquals(2, input.readUnsignedByte(), "Attached")
            output.writeByte(1)
            assertLoading(assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(input, mode)).observation, mode)
        }
        withViewer(listener) { socket, input, output ->
            requestConsent(socket, input, output, mode)
            owner.signal("allow-again")
            assertEquals(2, input.readUnsignedByte(), "Fresh consent")
            output.writeByte(1)
            val latest = assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(input, mode))
            assertLoading(latest.observation, mode)
            val view = OfflineWeatherObservationView()
            view.accept(latest)
            owner.signal("complete")
            awaitSuccess(input, output, view, mode)
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 0), view.status)
        }
    }

    private fun assertLoading(
        observation: OfflineSearchObservation,
        mode: OfflineObservationMode,
    ) {
        assertEquals(1L, observation.ordinal)
        assertEquals(OfflineSearchPhase.Loading, observation.phase)
        when (mode) {
            OfflineObservationMode.Phase -> {
                assertIs<OfflineObservationPayload.PhaseOnly>(observation.payload)
            }

            OfflineObservationMode.Display -> {
                val frame = assertIs<OfflineObservationPayload.Display>(observation.payload).frame
                assertEquals(WeatherDisplay.Search(CitySearchState.Loading("", 0)), frame.screen)
                assertEquals(listOf("Loading"), frame.active)
                assertEquals(mapOf(4 to 1L), frame.hits)
            }
        }
    }

    private fun requestConsent(
        socket: SSLSocket,
        input: DataInputStream,
        output: DataOutputStream,
        mode: OfflineObservationMode,
    ) {
        output.writeInt(mode.version)
        assertEquals(1, input.readUnsignedByte(), "Pending")
        socket.soTimeout = 250
        assertFailsWith<SocketTimeoutException> { input.readUnsignedByte() }
        socket.soTimeout = 15_000
    }

    private fun awaitSuccess(
        input: DataInputStream,
        output: DataOutputStream,
        view: OfflineWeatherObservationView,
        mode: OfflineObservationMode,
    ) {
        val deadline = TimeSource.Monotonic.markNow() + 10.seconds
        var lastUpdate: OfflineObservationPoll = OfflineObservationPoll.Drained(0)
        // The wire itself is demand-driven. Wait for the owner's asynchronous commit, not a guessed delay.
        while (deadline.hasNotPassedNow()) {
            output.writeByte(1)
            lastUpdate = ProtectedOfflineWeatherViewer.readObservation(input, mode)
            view.accept(lastUpdate)
            val status = view.status
            check(status != OfflineObservationViewStatus.Disconnected) { "Android owner closed before Success: $lastUpdate" }
            if (status is OfflineObservationViewStatus.Following && status.latest == OfflineSearchPhase.Success) {
                assertEquals(0L, status.missed, "Success arrived with skipped phases")
                val observed = assertIs<OfflineObservationPoll.Ready>(lastUpdate).observation
                assertEquals(2L, observed.ordinal)
                when (mode) {
                    OfflineObservationMode.Phase -> {
                        assertIs<OfflineObservationPayload.PhaseOnly>(observed.payload)
                    }

                    OfflineObservationMode.Display -> {
                        val frame = assertIs<OfflineObservationPayload.Display>(observed.payload).frame
                        assertEquals(WeatherDisplay.Search(CitySearchState.Success("", 0, emptyList())), frame.screen)
                        assertEquals(listOf("Success"), frame.active)
                        assertEquals(mapOf(6 to 1L), frame.hits)
                    }
                }
                return
            }
        }
        error("The same Android search never completed on the protected viewer: last=$lastUpdate, view=${view.status}")
    }

    private fun withViewer(
        listener: SSLServerSocket,
        exercise: (SSLSocket, DataInputStream, DataOutputStream) -> Unit,
    ) {
        val socket = listener.accept() as SSLSocket
        socket.use {
            socket.soTimeout = 15_000
            socket.startHandshake()
            exercise(socket, DataInputStream(socket.inputStream), DataOutputStream(socket.outputStream))
        }
    }
}

/** All owner signals and temporary material stay in the isolated emulator app's private files. */
private class EmulatorOwner(
    private val serial: String,
    private val folder: String,
) {
    private val path = "files/$folder"

    fun run(block: () -> Unit) {
        shell("sh -c 'mkdir -p files && mkdir -m 700 $path'")
        try {
            block()
        } finally {
            shell("rm -rf $path")
        }
    }

    fun provision(
        device: Path,
        viewer: Path,
        password: Path,
    ) {
        transfer(device, "device.p12")
        transfer(viewer, "viewer.der")
        transfer(password, "password")
    }

    fun signal(name: String) {
        check(name in setOf("allow", "allow-again", "complete", "host-first", "host-consent", "host-again", "host-complete", "host-success"))
        shell("touch $path/$name")
    }

    fun withProvider(
        port: Int,
        mode: OfflineObservationMode,
        block: () -> Unit,
    ) {
        val args =
            listOf(
                "-e",
                "class",
                "actron.example.weather.app.debug.ProtectedAndroidObservationTest",
                "-e",
                "actronProtectedE2e",
                "true",
                "-e",
                "actronProtectedFolder",
                folder,
                "-e",
                "actronProtectedPort",
                port.toString(),
                "-e",
                "actronProtectedMode",
                mode.name,
            )
        val expected =
            when (mode) {
                OfflineObservationMode.Phase -> "same-request"
                OfflineObservationMode.Display -> "same-request-redacted"
            }
        withInstrumentation(port, args, "actronProtectedResult=$expected", block)
    }

    fun withUiProvider(
        port: Int,
        block: () -> Unit,
    ) {
        require(port in 1..65535)
        shell("sh -c 'umask 077; printf %s $port > $path/port'")
        val args = listOf("-e", "class", "actron.example.weather.app.debug.ProtectedAndroidOwnerUiTest", "-e", "actronOwnerUiE2e", "true")
        withInstrumentation(port, args, "actronProtectedOwnerUiResult=same-request-closed", block)
    }

    private fun withInstrumentation(
        port: Int,
        args: List<String>,
        receipt: String,
        block: () -> Unit,
    ) {
        val tunnel = "tcp:$port"
        adb("-s", serial, "reverse", "--no-rebind", tunnel, tunnel)
        try {
            val log: File = File.createTempFile("actron-protected-emulator", ".log")
            try {
                runInstrumentation(args, receipt, log, block)
            } finally {
                log.delete()
            }
        } finally {
            adb("-s", serial, "reverse", "--remove", tunnel)
        }
    }

    private fun runInstrumentation(
        args: List<String>,
        receipt: String,
        log: File,
        block: () -> Unit,
    ) {
        val process: Process =
            ProcessBuilder(
                listOf("adb", "-s", serial, "shell", "am", "instrument", "-w", "-r") +
                    args + listOf("actron.example.weather.test/androidx.test.runner.AndroidJUnitRunner"),
            ).redirectErrorStream(true).redirectOutput(log).start()
        try {
            block()
            check(process.waitFor(25, TimeUnit.SECONDS)) { "Android owner did not finish" }
            val report = log.readText()
            check(process.exitValue() == 0 && "INSTRUMENTATION_CODE: -1" in report && report.lineSequence().any { it.trim() == "INSTRUMENTATION_STATUS: $receipt" } && "FAILURES!!!" !in report) {
                "Protected Android instrumentation did not pass"
            }
        } catch (failure: Exception) {
            val diagnostics = log.readLines().filter { it.startsWith("INSTRUMENTATION_STATUS: stack=") || it.startsWith("INSTRUMENTATION_FAILED") }.take(8)
            failure.addSuppressed(AssertionError("Android owner diagnostic: ${diagnostics.joinToString(" | ")}"))
            throw failure
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                // The caller already proved this is the disposable emulator.
                adb("-s", serial, "shell", "am", "force-stop", "actron.example.weather")
            }
        }
    }

    private fun shell(command: String) {
        adb("-s", serial, "shell", "run-as actron.example.weather $command")
    }

    private fun transfer(
        source: Path,
        name: String,
    ) {
        val log: File = File.createTempFile("actron-protected-provision", ".log")
        try {
            val process: Process =
                ProcessBuilder("adb", "-s", serial, "shell", "-T", "run-as actron.example.weather sh -c 'umask 077; cat > $path/$name'")
                    .redirectInput(source.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(log)
                    .start()
            try {
                check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Disposable identity provisioning failed" }
            } finally {
                process.destroyForcibly()
            }
        } finally {
            log.delete()
        }
    }
}

private fun adb(vararg args: String): String {
    val log: File = File.createTempFile("actron-protected-adb", ".log")
    try {
        val process: Process = ProcessBuilder(listOf("adb") + args).redirectErrorStream(true).redirectOutput(log).start()
        try {
            check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Disposable emulator command failed" }
            return log.readText()
        } finally {
            process.destroyForcibly()
        }
    } finally {
        log.delete()
    }
}
