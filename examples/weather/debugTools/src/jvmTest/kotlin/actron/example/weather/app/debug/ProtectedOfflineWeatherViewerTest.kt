@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.developer.session.DisposableReadSessionIdentities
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class ProtectedOfflineWeatherViewerTest {
    @Test
    fun authenticatedLoopbackStillRequiresOwnerApprovalAndReportsDroppedPhases() {
        DisposableReadSessionIdentities.withTemporaryIdentities { server, client, untrusted, impostor ->
            val router = OfflineWeatherViewerRouter()
            try {
                router.observe(OfflineSearchPhase.Idle)
                // A TLS client which is not the selected peer must not reach admission.
                withConnection(server, untrusted, router, { error("Untrusted peer requested approval") }, expectRejection = true) { socket ->
                    assertFailsWith<IOException> {
                        socket.startHandshake()
                        DataOutputStream(socket.outputStream).writeInt(1)
                        DataInputStream(socket.inputStream).readUnsignedByte()
                    }
                }
                withConnection(impostor, client, router, { error("Untrusted server reached admission") }, expectRejection = true) { socket ->
                    assertFailsWith<SSLException> { socket.startHandshake() }
                }
                withConnection(server, client, router, { error("Unsupported version requested approval") }) { socket ->
                    DataOutputStream(socket.outputStream).writeInt(2)
                    val response = DataInputStream(socket.inputStream)
                    assertEquals(0, response.readUnsignedByte())
                    assertEquals(-1, response.read())
                }
                val pending = CompletableFuture<Unit>()
                val approved = CompletableFuture<Boolean>()
                val approve: (OfflineViewerRequest) -> Boolean = {
                    pending.complete(Unit)
                    approved.get(5, TimeUnit.SECONDS)
                }
                withConnection(server, client, router, approve) { socket ->
                    val request = DataOutputStream(socket.outputStream)
                    val response = DataInputStream(socket.inputStream)
                    request.writeInt(1)
                    assertEquals(1, response.readUnsignedByte(), "Pending, not an observation")
                    router.observe(OfflineSearchPhase.Loading)
                    // Until the independent owner decision, an authenticated peer must not see
                    // attachment or observation bytes until an independent explicit decision.
                    socket.soTimeout = 200
                    assertFailsWith<SocketTimeoutException> { response.readUnsignedByte() }
                    socket.soTimeout = 5_000
                    pending.get(2, TimeUnit.SECONDS)
                    approved.complete(true)
                    assertEquals(2, response.readUnsignedByte(), "Attached only after owner consent")
                    // While the viewer is not reading, the Store-facing queue never waits for space.
                    router.observe(OfflineSearchPhase.Success)
                    router.observe(OfflineSearchPhase.Error)
                    val view = OfflineWeatherObservationView()
                    request.writeByte(1)
                    assertEquals(3, response.readUnsignedByte())
                    val ordinal = response.readLong()
                    assertEquals(3L, ordinal)
                    assertEquals(6, response.readUnsignedByte(), "Newest phase: Error, not the held Loading or Success")
                    view.accept(OfflineObservationPoll.Ready(OfflineSearchObservation(ordinal, OfflineSearchPhase.Error)))
                    request.writeByte(1)
                    assertEquals(4, response.readUnsignedByte())
                    val through = response.readLong()
                    assertEquals(3L, through)
                    view.accept(OfflineObservationPoll.Drained(through))
                    assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Error, 2), view.status)
                }
                // Reconnection needs a fresh grant, and starts from the current synthetic phase.
                withConnection(server, client, router, { false }) { socket ->
                    DataOutputStream(socket.outputStream).writeInt(1)
                    val response = DataInputStream(socket.inputStream)
                    assertEquals(1, response.readUnsignedByte())
                    assertEquals(0, response.readUnsignedByte())
                    assertEquals(-1, response.read())
                }
                withConnection(server, client, router, { true }) { socket ->
                    val request = DataOutputStream(socket.outputStream)
                    val response = DataInputStream(socket.inputStream)
                    request.writeInt(1)
                    assertEquals(1, response.readUnsignedByte())
                    assertEquals(2, response.readUnsignedByte())
                    request.writeByte(1)
                    assertEquals(3, response.readUnsignedByte())
                    assertEquals(1L, response.readLong())
                    assertEquals(6, response.readUnsignedByte(), "Error")
                    router.close()
                    request.writeByte(1)
                    assertEquals(5, response.readUnsignedByte(), "Closed session")
                    assertEquals(-1, response.read())
                }
            } finally {
                router.close()
            }
        }
    }

    @Test
    fun invalidDemandClosesOnlyThatConnectionAndReconnectNeedsNewConsent() {
        DisposableReadSessionIdentities.withTemporaryIdentities { server, client, _, _ ->
            val router = OfflineWeatherViewerRouter()
            val requests = mutableListOf<OfflineViewerRequest>()
            val approve: (OfflineViewerRequest) -> Boolean = {
                requests.add(it)
                true
            }
            val deny: (OfflineViewerRequest) -> Boolean = {
                requests.add(it)
                false
            }
            try {
                router.observe(OfflineSearchPhase.Idle)
                withConnection(server, client, router, approve, expectRejection = true) { socket ->
                    val request = DataOutputStream(socket.outputStream)
                    val response = DataInputStream(socket.inputStream)
                    request.writeInt(1)
                    assertEquals(1, response.readUnsignedByte())
                    assertEquals(2, response.readUnsignedByte())
                    request.writeByte(2)
                    assertEquals(-1, response.read(), "Malformed demand must disclose no observation")
                }
                router.observe(OfflineSearchPhase.Loading)
                withConnection(server, client, router, deny) { socket ->
                    DataOutputStream(socket.outputStream).writeInt(1)
                    val response = DataInputStream(socket.inputStream)
                    assertEquals(1, response.readUnsignedByte())
                    assertEquals(0, response.readUnsignedByte())
                    assertEquals(-1, response.read())
                }
                withConnection(server, client, router, approve) { socket ->
                    val request = DataOutputStream(socket.outputStream)
                    val response = DataInputStream(socket.inputStream)
                    request.writeInt(1)
                    assertEquals(1, response.readUnsignedByte())
                    assertEquals(2, response.readUnsignedByte())
                    request.writeByte(1)
                    assertEquals(
                        OfflineSearchObservation(1, OfflineSearchPhase.Loading),
                        assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(response)).observation,
                    )
                }
                assertEquals(3, requests.distinct().size, "A grant can never move to another connection")
            } finally {
                router.close()
            }
        }
    }

    @Test
    fun aStalledAuthenticatedPeerCannotDelayTheRealSearch() =
        runTest {
            val router = OfflineWeatherViewerRouter()
            val response = CompletableDeferred<List<CityOption>>()
            val requests = mutableListOf<String>()
            val observer =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) = router.observe(decision.snapshot.context.offlinePhase())
                }
            val store =
                MachineStore(
                    CitySearchMachine.create { query ->
                        requests += query
                        response.await()
                    },
                    CitySearchState.Idle(),
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                    observers = listOf(observer),
                )
            try {
                store.start()
                runCurrent()
                DisposableReadSessionIdentities.withTemporaryIdentities { server, client, _, _ ->
                    withConnection(server, client, router, { true }) { socket ->
                        val request = DataOutputStream(socket.outputStream)
                        val incoming = DataInputStream(socket.inputStream)
                        request.writeInt(1)
                        assertEquals(1, incoming.readUnsignedByte())
                        assertEquals(2, incoming.readUnsignedByte())
                        request.writeByte(1)
                        assertEquals(3, incoming.readUnsignedByte())
                        assertEquals(1L, incoming.readLong())
                        assertEquals(1, incoming.readUnsignedByte(), "Idle")
                        val view = OfflineWeatherObservationView()
                        view.accept(OfflineObservationPoll.Ready(OfflineSearchObservation(1, OfflineSearchPhase.Idle)))

                        // The client has not requested another frame. The actual Store and its
                        // timer continue, independent of the TLS worker waiting for client demand.
                        store.dispatch(CitySearchAction.ChangeQuery("Synthetic private input"))
                        runCurrent()
                        advanceTimeBy(349.milliseconds)
                        runCurrent()
                        assertIs<CitySearchState.Debouncing>(store.state.value.context)
                        assertEquals(emptyList(), requests)
                        advanceTimeBy(1.milliseconds)
                        runCurrent()
                        assertIs<CitySearchState.Loading>(store.state.value.context)
                        assertEquals(listOf("Synthetic private input"), requests)

                        request.writeByte(1)
                        assertEquals(3, incoming.readUnsignedByte())
                        val ordinal = incoming.readLong()
                        assertEquals(3L, ordinal)
                        assertEquals(4, incoming.readUnsignedByte(), "Newest phase: Loading")
                        view.accept(OfflineObservationPoll.Ready(OfflineSearchObservation(ordinal, OfflineSearchPhase.Loading)))
                        request.writeByte(1)
                        assertEquals(4, incoming.readUnsignedByte(), "Current tail watermark")
                        val through = incoming.readLong()
                        assertEquals(3L, through)
                        view.accept(OfflineObservationPoll.Drained(through))
                        assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 1), view.status)
                    }
                    withConnection(server, client, router, { true }) { socket ->
                        val request = DataOutputStream(socket.outputStream)
                        val incoming = DataInputStream(socket.inputStream)
                        request.writeInt(1)
                        assertEquals(1, incoming.readUnsignedByte())
                        assertEquals(2, incoming.readUnsignedByte())
                        request.writeByte(1)
                        assertEquals(3, incoming.readUnsignedByte())
                        assertEquals(1L, incoming.readLong())
                        assertEquals(4, incoming.readUnsignedByte(), "Loading")
                        response.complete(emptyList())
                        runCurrent()
                        assertIs<CitySearchState.Success>(store.state.value.context)
                        request.writeByte(1)
                        assertEquals(3, incoming.readUnsignedByte())
                        assertEquals(2L, incoming.readLong())
                        assertEquals(5, incoming.readUnsignedByte(), "Success")
                        assertEquals(listOf("Synthetic private input"), requests)
                    }
                }
            } finally {
                router.close()
                store.closeAndJoin()
            }
        }

    @Test
    fun protectedDisplayIsVersionedAndBoundedWithoutSharingThePhaseOnlyProtocol() {
        val mode = OfflineObservationMode.Display
        val router = OfflineWeatherViewerRouter(mode)
        val loading = WeatherRecordingFrame(WeatherDisplay.Search(CitySearchState.Loading("", 0)), listOf("Loading"), mapOf(4 to 1L))
        val success = WeatherRecordingFrame(WeatherDisplay.Search(CitySearchState.Success("", 0, emptyList())), listOf("Success"), mapOf(6 to 1L))
        try {
            router.observe(OfflineObservationPayload.Display(loading))
            assertEquals(OfflineViewerRequestResult.UnsupportedVersion, router.requestAttach(OfflineObservationMode.Phase.version))
            DisposableReadSessionIdentities.withTemporaryIdentities { server, client, _, _ ->
                withConnection(server, client, router, { true }) { socket ->
                    val request = DataOutputStream(socket.outputStream)
                    val incoming = DataInputStream(socket.inputStream)
                    request.writeInt(mode.version)
                    assertEquals(ProtectedOfflineWeatherViewer.PENDING, incoming.readUnsignedByte())
                    assertEquals(ProtectedOfflineWeatherViewer.ATTACHED, incoming.readUnsignedByte())
                    request.writeByte(ProtectedOfflineWeatherViewer.NEXT)
                    val first = assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(incoming, mode)).observation
                    assertEquals(OfflineSearchObservation(1, OfflineObservationPayload.Display(loading)), first)
                    router.observe(OfflineObservationPayload.Display(success))
                    request.writeByte(ProtectedOfflineWeatherViewer.NEXT)
                    val second = assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(incoming, mode)).observation
                    assertEquals(OfflineSearchObservation(2, OfflineObservationPayload.Display(success)), second)
                }
            }
        } finally {
            router.close()
        }
        // Bad lengths fail before the parser or an allocation can touch the declared body.
        val malformed = ByteArrayOutputStream()
        DataOutputStream(malformed).use {
            it.writeByte(6)
            it.writeLong(1)
            it.writeInt(WeatherLiveSearchSnapshot.MAX_BYTES + 1)
        }
        assertFailsWith<IllegalArgumentException> {
            ProtectedOfflineWeatherViewer.readObservation(DataInputStream(ByteArrayInputStream(malformed.toByteArray())), mode)
        }
        assertFailsWith<IllegalArgumentException> {
            ProtectedOfflineWeatherViewer.readObservation(DataInputStream(ByteArrayInputStream(malformed.toByteArray())))
        }
    }

    private fun withConnection(
        server: SSLContext,
        client: SSLContext,
        router: OfflineWeatherViewerRouter,
        approve: (OfflineViewerRequest) -> Boolean,
        expectRejection: Boolean = false,
        exercise: (SSLSocket) -> Unit,
    ) {
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val listener = server.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
        listener.use {
            listener.needClientAuth = true
            listener.enabledProtocols = arrayOf("TLSv1.3")
            listener.soTimeout = 5_000
            val worker =
                FutureTask<Unit> {
                    val socket = listener.accept() as SSLSocket
                    if (expectRejection) {
                        val failure = assertFailsWith<IOException> { ProtectedOfflineWeatherViewer.serve(socket, router, approve) }
                        assertFalse(failure is SocketTimeoutException, "Rejection must terminate, not merely time out")
                    } else {
                        ProtectedOfflineWeatherViewer.serve(socket, router, approve)
                    }
                }.also { Thread(it).start() }
            try {
                (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use { socket ->
                    socket.enabledProtocols = arrayOf("TLSv1.3")
                    socket.soTimeout = 5_000
                    exercise(socket)
                }
            } finally {
                listener.close()
                worker.get(10, TimeUnit.SECONDS)
            }
        }
    }
}
