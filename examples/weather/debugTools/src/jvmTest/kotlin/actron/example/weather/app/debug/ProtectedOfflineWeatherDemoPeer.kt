package actron.example.weather.app.debug

import actron.developer.session.DisposableReadSessionIdentities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

internal sealed interface ProtectedDemoViewerStatus {
    data object Connecting : ProtectedDemoViewerStatus

    data object AwaitingApproval : ProtectedDemoViewerStatus

    data class Attached(
        val observation: OfflineObservationViewStatus,
    ) : ProtectedDemoViewerStatus

    data object Disconnected : ProtectedDemoViewerStatus

    data object Failed : ProtectedDemoViewerStatus
}

/** One disposable, local peer. Its wire view is separate from the owner Store and its router. */
internal class ProtectedOfflineWeatherDemoPeer : AutoCloseable {
    private val consent = CompletableFuture<Boolean>()
    private val stopSignal = CompletableFuture<Unit>()
    private val mutableStatus = MutableStateFlow<ProtectedDemoViewerStatus>(ProtectedDemoViewerStatus.Connecting)
    val status = mutableStatus.asStateFlow()

    fun approve() {
        if (status.value == ProtectedDemoViewerStatus.AwaitingApproval) consent.complete(true)
    }

    override fun close() {
        stopSignal.complete(Unit)
        consent.complete(false)
    }

    suspend fun run(session: OfflineWeatherDemoSession) =
        withContext(Dispatchers.IO) {
            try {
                val (server, client) = DisposableReadSessionIdentities.localPair()
                if (!stopSignal.isDone) runPeer(server, client, session)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (!stopSignal.isDone) mutableStatus.value = ProtectedDemoViewerStatus.Failed
            } finally {
                if (mutableStatus.value != ProtectedDemoViewerStatus.Failed) {
                    mutableStatus.value = ProtectedDemoViewerStatus.Disconnected
                }
            }
        }

    private fun runPeer(
        server: SSLContext,
        client: SSLContext,
        session: OfflineWeatherDemoSession,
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
                    session.serveProtectedViewer(socket) { awaitConsent() }
                }
            val workerThread = Thread(worker, "actron-protected-demo")
            workerThread.start()
            try {
                (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use(::observe)
            } finally {
                consent.complete(false)
                listener.close()
                worker.get(10, TimeUnit.SECONDS)
            }
        }
    }

    private fun awaitConsent(): Boolean =
        try {
            consent.get(30, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            false
        }

    private fun observe(socket: SSLSocket) {
        socket.enabledProtocols = arrayOf("TLSv1.3")
        socket.soTimeout = 35_000
        socket.startHandshake()
        val outgoing = DataOutputStream(socket.outputStream)
        val incoming = DataInputStream(socket.inputStream)
        outgoing.write(OfflineObservationControlWire.encodeVersionRequest(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION))
        if (OfflineObservationControlWire.decodeAdmission(byteArrayOf(incoming.readByte())) != OfflineViewerAdmissionSignal.Pending) return
        mutableStatus.value = ProtectedDemoViewerStatus.AwaitingApproval
        if (OfflineObservationControlWire.decodeAdmission(byteArrayOf(incoming.readByte())) != OfflineViewerAdmissionSignal.Attached) return
        socket.soTimeout = 5_000
        val view = OfflineWeatherObservationView()
        // The viewer deliberately pulls at its own rate, never from a Store commit callback.
        while (!stopSignal.isDone) {
            outgoing.write(OfflineObservationControlWire.encodeNext())
            view.accept(ProtectedOfflineWeatherViewer.readObservation(incoming))
            if (view.status == OfflineObservationViewStatus.Disconnected) return
            mutableStatus.value = ProtectedDemoViewerStatus.Attached(view.status)
            // Bound demand on this developer-only I/O worker; the owner never waits for it.
            try {
                stopSignal.get(250, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                continue
            }
        }
    }
}
