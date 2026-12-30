package actron.example.weather.app.debug

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket

/** Synthetic developer fixture. The caller owns a local, mutually authenticated TLS socket and worker. */
internal object ProtectedOfflineWeatherViewer {
    /**
     * Only the local session owner can authorize a negotiated request. One client's demand
     * drains at most one bounded display or phase frame. No application IDs, raw values or commands cross
     * this boundary, and no socket operation runs under the router's monitor.
     */
    fun serve(
        socket: SSLSocket,
        router: OfflineWeatherViewerRouter,
        approve: (OfflineViewerRequest) -> Boolean,
    ) {
        provide(socket, router, approve, clientProvider = false)
    }

    /** Test-only Android provider connects through adb reverse to the mutually authenticating viewer. */
    fun provideOverReverseTunnel(
        socket: SSLSocket,
        router: OfflineWeatherViewerRouter,
        approve: (OfflineViewerRequest) -> Boolean,
    ) {
        provide(socket, router, approve, clientProvider = true)
    }

    private fun provide(
        socket: SSLSocket,
        router: OfflineWeatherViewerRouter,
        approve: (OfflineViewerRequest) -> Boolean,
        clientProvider: Boolean,
    ) {
        socket.use {
            require(socket.inetAddress.isLoopbackAddress)
            require(socket.useClientMode == clientProvider)
            if (!clientProvider) require(socket.needClientAuth)
            socket.soTimeout = 5_000
            socket.startHandshake()
            val tls: SSLSession = socket.session
            check(tls.peerCertificates.isNotEmpty())
            check(requireNotNull(tls.localCertificates).isNotEmpty())
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            // The very same admission and demand session is used by message transports.
            OfflineWeatherMessageSession(router).use { session ->
                serveSession(session, input, output, approve)
            }
        }
    }

    private fun serveSession(
        session: OfflineWeatherMessageSession,
        input: DataInputStream,
        output: DataOutputStream,
        approve: (OfflineViewerRequest) -> Boolean,
    ) {
        val versionRequest = ByteArray(OfflineObservationControlWire.VERSION_REQUEST_BYTES)
        input.readFully(versionRequest)
        if (!writeReply(session.receive(versionRequest), output)) return
        val pending = session.pendingRequest
        check(pending is OfflineMessageConsent.Pending)
        val decision = session.decide(pending.request, approve(pending.request))
        if (decision !is OfflineOwnerDecision.Respond || !writeReply(decision.reply, output)) return
        while (true) {
            val demand = input.read()
            if (demand == -1) return
            if (!writeReply(session.receive(byteArrayOf(demand.toByte())), output)) return
        }
    }

    private fun writeReply(
        reply: OfflineMessageReply,
        output: DataOutputStream,
    ): Boolean =
        when (reply) {
            is OfflineMessageReply.Frame -> {
                output.write(reply.bytes)
                true
            }

            is OfflineMessageReply.FinalFrame -> {
                output.write(reply.bytes)
                false
            }

            OfflineMessageReply.Closed -> {
                throw IOException("Invalid synthetic viewer request")
            }
        }

    fun readObservation(
        input: DataInputStream,
        mode: OfflineObservationMode = OfflineObservationMode.Phase,
    ): OfflineObservationPoll {
        val kind = input.readUnsignedByte()
        val header = ByteArray(OfflineObservationWire.headerSize(kind, mode))
        header[0] = kind.toByte()
        input.readFully(header, 1, header.size - 1)
        // A stream must validate the declared length before reserving any body bytes.
        val size = OfflineObservationWire.bodySize(header, mode)
        val frame = header.copyOf(header.size + size)
        input.readFully(frame, header.size, size)
        return when (val packet = OfflineObservationWire.decode(frame, mode)) {
            is OfflineObservationPacket.Phase -> {
                OfflineObservationPoll.Ready(OfflineSearchObservation(packet.ordinal, packet.phase))
            }

            is OfflineObservationPacket.Display -> {
                OfflineObservationPoll.Ready(
                    OfflineSearchObservation(packet.ordinal, OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.decode(packet.bytes))),
                )
            }

            is OfflineObservationPacket.Drained -> {
                OfflineObservationPoll.Drained(packet.through)
            }

            OfflineObservationPacket.Closed -> {
                OfflineObservationPoll.Closed
            }
        }
    }

    const val NEXT = OfflineObservationControlWire.NEXT_CODE
    const val PENDING = OfflineObservationControlWire.PENDING_CODE
    const val ATTACHED = OfflineObservationControlWire.ATTACHED_CODE
}
