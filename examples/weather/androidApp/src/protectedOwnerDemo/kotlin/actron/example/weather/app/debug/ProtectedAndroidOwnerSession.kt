package actron.example.weather.app.debug

import actron.core.InputAttribution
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
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.coroutines.EmptyCoroutineContext

/** Owns exactly one synthetic Store and the independently approved local viewer connection. */
internal class ProtectedAndroidOwnerSession(
    folder: File,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val consent = ProtectedOwnerConsent()
    private val transport = OwnerSocketSlot()
    private val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
    private val setup by lazy { readSetup(folder) }
    private val response = CompletableDeferred<List<CityOption>>()
    private val requestCount = MutableStateFlow(0)
    val requests = requestCount.asStateFlow()
    private val connectionMessage = MutableStateFlow("Local viewer only")
    val message = connectionMessage.asStateFlow()

    private val observer =
        object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
            override fun onCommitted(
                input: InputAttribution,
                machineInput: MachineInput<CitySearchAction>,
                decision: Decision<CitySearchState, Unit, CitySearchEvent>,
            ) {
                router.observe(OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.capture(decision)))
            }
        }
    private val store =
        MachineStore(
            CitySearchMachine.create {
                requestCount.update { it + 1 }
                response.await()
            },
            CitySearchState.Idle(),
            scope,
            observers = listOf(observer),
        )
    val state = store.state

    fun start() = store.start()

    fun search() = store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-NATIVE-QUERY"))

    fun complete() {
        response.complete(listOf(CityOption(City("PRIVATE-NATIVE-CITY", 61.123456, -73.654321), "PRIVATE-NATIVE-REGION")))
    }

    fun connect() {
        if (!consent.connect()) return
        Log.i("ActronOwnerDemo", "Connection requested by local owner")
        scope.launch(Dispatchers.IO) {
            try {
                val endpoint = setup
                val socket = endpoint.tls.socketFactory.createSocket() as SSLSocket
                socket.use {
                    if (!transport.claim(socket)) return@launch
                    try {
                        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                        socket.connect(InetSocketAddress(loopback, endpoint.port), 5_000)
                        Log.i("ActronOwnerDemo", "Loopback socket connected")
                        socket.enabledProtocols = arrayOf("TLSv1.3")
                        ProtectedOfflineWeatherViewer.provideOverReverseTunnel(socket, router) { request ->
                            Log.i("ActronOwnerDemo", "Negotiated local consent request")
                            runBlocking { consent.await(request) }.also { allowed ->
                                Log.i("ActronOwnerDemo", if (allowed) "Owner allowed" else "Owner refused")
                            }
                        }
                    } finally {
                        transport.release(socket)
                    }
                }
                connectionMessage.value = "Local viewer disconnected"
            } catch (failure: Exception) {
                // Synthetic developer diagnostics: no exception message, endpoint, payload or identity material.
                Log.w(
                    "ActronOwnerDemo",
                    "Connection failed: ${failure.javaClass.name}: ${failure.stackTrace.take(6).joinToString(" | ")}",
                )
                connectionMessage.value = "Local viewer unavailable"
            } finally {
                consent.disconnected()
                Log.i("ActronOwnerDemo", "Connection ended")
            }
        }
    }

    override fun close() {
        Log.i("ActronOwnerDemo", "Owner session closing")
        consent.close()
        router.close()
        transport.close()
        store.close()
        response.cancel()
        scope.cancel()
    }

    private fun readSetup(folder: File): Endpoint {
        val portFile = File(folder, "port")
        val port = portFile.readText().trim().toInt()
        require(port in 1..65535)
        check(portFile.delete())
        return Endpoint(port, loadOfflineDeviceIdentity(folder))
    }

    private data class Endpoint(
        val port: Int,
        val tls: SSLContext,
    )
}

/** An unconnected socket is registered before connect; close races are terminal, never ignored. */
private class OwnerSocketSlot : AutoCloseable {
    private sealed interface State {
        data object Empty : State

        data class Owned(
            val socket: SSLSocket,
        ) : State

        data object Closed : State
    }

    private var state: State = State.Empty

    @Synchronized
    fun claim(socket: SSLSocket): Boolean {
        if (state != State.Empty) return false
        state = State.Owned(socket)
        return true
    }

    @Synchronized
    fun release(socket: SSLSocket) {
        val current = state
        if (current is State.Owned && current.socket === socket) state = State.Empty
    }

    override fun close() {
        val old =
            synchronized(this) {
                val previous = state
                state = State.Closed
                previous
            }
        if (old is State.Owned) {
            // Terminal ownership is already revoked. Socket shutdown can do TLS I/O;
            // dispatch independently of the canceled session to avoid blocking the Activity.
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { old.socket.close() } }
        }
    }
}
