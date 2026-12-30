@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.developer.session.ReadOnlyMessageSession
import actron.developer.session.ReadOwnerDecision
import actron.developer.session.ReadSessionConsent
import actron.developer.session.ReadSessionReply
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.ChannelOverflow
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Explicit simulator-only transport witness. The phone dials outbound but remains
 * the logical provider. Only the local test controls consent and the synthetic Store.
 */
class IosReverseObservationWitnessTest {
    @Test
    fun actualNativeProviderKeepsConsentAndBackpressureAcrossReverseWss() =
        runBlocking {
            withTimeout(60.seconds) {
                val endpoint = LocalViewerEndpoint.fromEnvironment()
                val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
                val owner = NativeSyntheticOwner(this, router)
                val client =
                    HttpClient(Darwin) {
                        followRedirects = false
                        install(WebSockets) {
                            // Full encoded Display packet includes the 13-byte header.
                            maxFrameSize = OfflineObservationWire.MAX_ENCODED_DISPLAY_BYTES.toLong()
                            channels {
                                incoming = bounded(capacity = 1, onOverflow = ChannelOverflow.CLOSE)
                                outgoing = bounded(capacity = 1, onOverflow = ChannelOverflow.SUSPEND)
                            }
                        }
                    }
                try {
                    owner.start()
                    assertUntrustedServerRejected(client, endpoint)
                    client.underLocalAuthority(endpoint, router) {
                        // Viewer tries Next before the local owner decides.
                        negotiate()
                        assertEquals(ReadSessionReply.Closed, protocol.receive(receiveBinary()))
                    }
                    client.underLocalAuthority(endpoint, router) {
                        val pending = negotiate()
                        assertIs<ReadSessionReply.FinalFrame>(decide(pending, false))
                    }
                    client.underLocalAuthority(endpoint, router) {
                        val pending = negotiate()
                        assertIs<ReadSessionReply.Frame>(decide(pending, true))
                        assertDisplay(read(), OfflineSearchPhase.Idle)
                        assertTrue(socket.incoming.tryReceive().isFailure)
                        owner.finishSearch()
                        assertTrue(socket.incoming.tryReceive().isFailure)
                        val latest = assertDisplay(read(), OfflineSearchPhase.Success)
                        assertTrue(latest.ordinal > 2)
                        assertEquals(OfflineObservationPacket.Drained(latest.ordinal), packet(read()))
                        assertEquals(ReadSessionReply.Closed, protocol.receive(receiveBinary()))
                    }
                    client.underLocalAuthority(endpoint, router) {
                        val pending = negotiate()
                        assertIs<ReadSessionReply.Frame>(decide(pending, true))
                        val baseline = assertDisplay(read(), OfflineSearchPhase.Success)
                        assertEquals(1L, baseline.ordinal)
                        assertEquals(1, owner.calls)
                        router.close()
                        val revoked = assertIs<ReadSessionReply.FinalFrame>(read())
                        assertEquals(OfflineObservationPacket.Closed, OfflineObservationWire.decode(revoked.bytes, OfflineObservationMode.Display))
                    }
                } finally {
                    withContext(NonCancellable) {
                        try {
                            client.close()
                        } finally {
                            router.close()
                            owner.close()
                        }
                    }
                }
            }
        }

    private suspend fun assertUntrustedServerRejected(
        client: HttpClient,
        endpoint: LocalViewerEndpoint,
    ) {
        val error =
            assertFailsWith<DarwinHttpRequestException> {
                client.webSocket(endpoint.untrustedUrl, request = { header(HttpHeaders.SecWebSocketProtocol, endpoint.protocol) }) {
                    error("Untrusted simulator viewer reached the application protocol")
                }
            }
        assertEquals(NSURLErrorDomain, error.origin.domain)
        assertTrue(error.origin.code in setOf(NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasUnknownRoot))
    }

    private fun packet(reply: ReadSessionReply): OfflineObservationPacket = OfflineObservationWire.decode(assertIs<ReadSessionReply.Frame>(reply).bytes, OfflineObservationMode.Display)

    private fun assertDisplay(
        reply: ReadSessionReply,
        phase: OfflineSearchPhase,
    ): OfflineObservationPacket.Display {
        val observation = assertIs<OfflineObservationPacket.Display>(packet(reply))
        val screen = assertIs<WeatherDisplay.Search>(WeatherLiveSearchSnapshot.decode(observation.bytes).screen)
        assertEquals(phase, screen.state.offlinePhase())
        return observation
    }
}

private class LocalViewerEndpoint(
    val port: Int,
    val untrustedPort: Int,
    val protocol: String,
) {
    init {
        require(port in 1024..65535 && untrustedPort in 1024..65535 && port != untrustedPort)
        require(protocol.matches(Regex("actron-ios-[A-Za-z0-9_-]{32}")))
    }

    val url: String get() = "wss://127.0.0.1:$port/observe"
    val untrustedUrl: String get() = "wss://127.0.0.1:$untrustedPort/observe"

    companion object {
        fun fromEnvironment(): LocalViewerEndpoint =
            LocalViewerEndpoint(
                checkNotNull(getenv("ACTRON_IOS_OBSERVATION_PORT")).toKString().toInt(),
                checkNotNull(getenv("ACTRON_IOS_OBSERVATION_UNTRUSTED_PORT")).toKString().toInt(),
                checkNotNull(getenv("ACTRON_IOS_OBSERVATION_PROTOCOL")).toKString(),
            )
    }
}

/** Transport owns the socket; existing common protocol owns consent and the queue. */
private class NativeProviderSession(
    val socket: DefaultClientWebSocketSession,
    val protocol: ReadOnlyMessageSession<OfflineViewerRequest>,
) {
    suspend fun receiveBinary(): ByteArray = assertIs<Frame.Binary>(socket.incoming.receive()).data

    suspend fun negotiate(): OfflineViewerRequest {
        val reply = assertIs<ReadSessionReply.Frame>(protocol.receive(receiveBinary()))
        assertEquals(OfflineViewerAdmissionSignal.Pending, OfflineObservationControlWire.decodeAdmission(reply.bytes))
        send(reply)
        return assertIs<ReadSessionConsent.Pending<OfflineViewerRequest>>(protocol.pendingRequest).request
    }

    suspend fun decide(
        pending: OfflineViewerRequest,
        allow: Boolean,
    ): ReadSessionReply {
        val reply = assertIs<ReadOwnerDecision.Respond>(protocol.decide(pending, allow)).reply
        send(reply)
        return reply
    }

    suspend fun read(): ReadSessionReply {
        val reply = protocol.receive(receiveBinary())
        send(reply)
        return reply
    }

    private suspend fun send(reply: ReadSessionReply) {
        when (reply) {
            is ReadSessionReply.Frame -> socket.send(Frame.Binary(true, reply.bytes))
            is ReadSessionReply.FinalFrame -> socket.send(Frame.Binary(true, reply.bytes))
            ReadSessionReply.Closed -> Unit
        }
    }
}

private suspend fun HttpClient.underLocalAuthority(
    endpoint: LocalViewerEndpoint,
    router: OfflineWeatherViewerRouter,
    block: suspend NativeProviderSession.() -> Unit,
) {
    // Foundation uses its standard trust evaluation. The disposable simulator alone
    // trusts the generated test CA; no certificate-ignore or app-global trust hook.
    webSocket(endpoint.url, request = { header(HttpHeaders.SecWebSocketProtocol, endpoint.protocol) }) {
        check(call.response.headers[HttpHeaders.SecWebSocketProtocol] == endpoint.protocol)
        assertEquals(OfflineObservationWire.MAX_ENCODED_DISPLAY_BYTES.toLong(), maxFrameSize)
        val protocol = OfflineWeatherMessageSession(router)
        try {
            NativeProviderSession(this, protocol).block()
        } finally {
            protocol.close()
            close(CloseReason(CloseReason.Codes.NORMAL, "Fixture complete"))
        }
    }
}

private class NativeSyntheticOwner(
    scope: CoroutineScope,
    router: OfflineWeatherViewerRouter,
) {
    private val request = CompletableDeferred<String>()
    private val response = CompletableDeferred<List<CityOption>>()
    private val initialized = CompletableDeferred<Unit>()
    private val committed = CompletableDeferred<Unit>()
    private val callCount = atomic(0)
    val calls: Int get() = callCount.value

    private val observer =
        object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
            override fun onCommitted(
                input: InputAttribution,
                machineInput: MachineInput<CitySearchAction>,
                decision: Decision<CitySearchState, Unit, CitySearchEvent>,
            ) {
                router.observe(OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.capture(decision)))
                when (decision.snapshot.context) {
                    is CitySearchState.Idle -> initialized.complete(Unit)
                    is CitySearchState.Success -> committed.complete(Unit)
                    else -> Unit
                }
            }
        }
    private val store =
        MachineStore(
            CitySearchMachine.create { query ->
                callCount.incrementAndGet()
                request.complete(query)
                response.await()
            },
            CitySearchState.Idle(),
            scope,
            observers = listOf(observer),
        )

    suspend fun start() {
        store.start()
        initialized.await()
    }

    suspend fun finishSearch() {
        store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-IOS-QUERY"))
        assertEquals("PRIVATE-IOS-QUERY", request.await())
        response.complete(listOf(CityOption(City("PRIVATE-IOS-CITY", 61.123456, -73.654321), "PRIVATE-IOS-REGION")))
        committed.await()
        assertIs<CitySearchState.Success>(store.state.value.context)
        assertEquals(1, calls)
    }

    suspend fun close() {
        store.closeAndJoin()
        response.cancel()
    }
}
