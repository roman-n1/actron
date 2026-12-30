@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.developer.inspector.PrivateMcpReadBridge
import actron.developer.session.DisposableReadSessionIdentities
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.BufferedReader
import java.io.PrintWriter
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.time.Duration.Companion.milliseconds

/** Explicit developer JVM fixture runner. The MCP client gets no access to the owner's action channel. */
object WeatherLiveMcpFixture {
    @JvmStatic
    fun main(args: Array<String>) =
        runTest {
            require(args.size == 2)
            val owner = SyntheticMcpOwner(this)
            try {
                owner.store.start()
                runCurrent()
                val grant = CompletableFuture<Boolean>()
                // The independent local fixture owner, not the MCP server, controls this request.
                withProtectedViewer(owner.router, grant) { source ->
                    PrivateMcpReadBridge { source.snapshot().toString().encodeToByteArray() }.use { bridge ->
                        withMcpVerifier(args[0], args[1], listOf(bridge.path.toString())) { client ->
                            client.expect("awaiting-owner")
                            check(grant.complete(true)) { "Local owner decision expired" }
                            client.signal("approved")
                            client.expect("idle-observed")
                            owner.search()
                            client.signal("search-started")
                            client.expect("loading-observed")
                            owner.complete()
                            client.signal("search-completed")
                            client.expect("success-observed")
                            owner.router.close()
                            client.signal("revoked")
                            client.expect("closed-observed")
                        }
                    }
                }
            } finally {
                owner.close()
            }
            println("Live synthetic Store verified via protected display v2 and independent read-only MCP stdio client")
        }
}

private class SyntheticMcpOwner(
    private val scope: TestScope,
) {
    val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
    private val response = CompletableDeferred<List<CityOption>>()
    private val observer =
        object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
            override fun onCommitted(
                input: InputAttribution,
                machineInput: MachineInput<CitySearchAction>,
                decision: Decision<CitySearchState, Unit, CitySearchEvent>,
            ) = router.observe(OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.capture(decision)))
        }
    val store =
        MachineStore(
            CitySearchMachine.create { response.await() },
            CitySearchState.Idle(),
            scope.backgroundScope,
            clock = MachineClock.monotonic(scope.testScheduler.timeSource),
            coroutineContext = scope.coroutineContext,
            observers = listOf(observer),
        )

    fun search() {
        store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-MCP-LIVE-QUERY"))
        scope.runCurrent()
        scope.advanceTimeBy(350.milliseconds)
        scope.runCurrent()
        check(store.state.value.context is CitySearchState.Loading)
    }

    fun complete() {
        response.complete(listOf(CityOption(City("PRIVATE-MCP-LIVE-CITY", 61.123456, -73.654321), "PRIVATE-MCP-LIVE-REGION")))
        scope.runCurrent()
        check(store.state.value.context is CitySearchState.Success)
    }

    suspend fun close() {
        router.close()
        store.closeAndJoin()
        response.cancel()
    }
}

private inline fun withProtectedViewer(
    router: OfflineWeatherViewerRouter,
    grant: CompletableFuture<Boolean>,
    exercise: (ProtectedWeatherMcpReadSource) -> Unit,
) {
    val (server, client) = DisposableReadSessionIdentities.localPair()
    val loopback = requireNotNull(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val listener = server.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
    listener.use {
        listener.needClientAuth = true
        listener.enabledProtocols = arrayOf("TLSv1.3")
        listener.soTimeout = 5_000
        val worker =
            FutureTask<Unit> {
                val socket = listener.accept() as SSLSocket
                ProtectedOfflineWeatherViewer.serve(socket, router) {
                    try {
                        requireNotNull(grant.get(30, TimeUnit.SECONDS))
                    } catch (_: TimeoutException) {
                        grant.complete(false)
                        false
                    }
                }
            }.also { Thread(it, "actron-mcp-fixture-provider").start() }
        try {
            (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use { socket ->
                socket.enabledProtocols = arrayOf("TLSv1.3")
                socket.soTimeout = 5_000
                socket.startHandshake()
                ProtectedWeatherMcpReadSource(socket, grant).use(exercise)
            }
        } finally {
            grant.complete(false)
            listener.close()
            worker.get(10, TimeUnit.SECONDS)
        }
    }
}

internal fun withMcpVerifier(
    python: String,
    script: String,
    arguments: List<String>,
    exercise: (VerifierMilestones) -> Unit,
) {
    val process = requireNotNull(ProcessBuilder(listOf(python, script) + arguments).redirectError(ProcessBuilder.Redirect.INHERIT).start())
    try {
        val milestones = VerifierMilestones(process.inputStream.bufferedReader(), process.outputStream.writer().let(::PrintWriter))
        exercise(milestones)
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Independent MCP verifier failed" }
    } finally {
        process.destroyForcibly()
        process.waitFor(5, TimeUnit.SECONDS)
        process.inputStream.close()
        process.outputStream.close()
    }
}

/** Test-owner synchronization only. These streams are never exposed to MCP tools or the bridge. */
internal class VerifierMilestones(
    private val output: BufferedReader,
    private val input: PrintWriter,
) {
    fun expect(expected: String) {
        val line = requireNotNull(CompletableFuture.supplyAsync { output.readLine().orEmpty() }.get(20, TimeUnit.SECONDS))
        check(line == expected) { "Independent MCP verifier did not reach expected milestone: $expected" }
    }

    fun signal(value: String) {
        input.println(value)
        input.flush()
        check(!input.checkError())
    }
}
