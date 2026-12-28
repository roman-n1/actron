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
            val versionRequest = ByteArray(OfflineObservationControlWire.VERSION_REQUEST_BYTES)
            input.readFully(versionRequest)
            when (val admission = router.requestAttach(OfflineObservationControlWire.decodeVersionRequest(versionRequest))) {
                is OfflineViewerRequestResult.Pending -> servePending(admission.request, router, input, output, approve)
                else -> output.write(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Denied))
            }
        }
    }

    private fun servePending(
        request: OfflineViewerRequest,
        router: OfflineWeatherViewerRouter,
        input: DataInputStream,
        output: DataOutputStream,
        approve: (OfflineViewerRequest) -> Boolean,
    ) {
        try {
            output.write(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Pending))
            if (!approve(request)) {
                output.write(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Denied))
                return
            }
            when (val attached = router.allow(request)) {
                is OfflineViewerAttachResult.Attached -> serveAttached(attached.key, router, input, output)
                OfflineViewerAttachResult.Denied -> output.write(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Denied))
            }
        } finally {
            router.cancel(request)
        }
    }

    private fun serveAttached(
        key: OfflineViewerAttachment,
        router: OfflineWeatherViewerRouter,
        input: DataInputStream,
        output: DataOutputStream,
    ) {
        try {
            output.write(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Attached))
            while (true) {
                when (input.read()) {
                    -1 -> return
                    NEXT -> if (!writeObservation(router.poll(key).update, output)) return
                    else -> throw IOException("Invalid synthetic viewer request")
                }
            }
        } finally {
            router.detach(key)
        }
    }

    private fun writeObservation(
        update: OfflineObservationPoll,
        output: DataOutputStream,
    ): Boolean {
        val packet =
            when (update) {
                is OfflineObservationPoll.Ready -> {
                    when (val payload = update.observation.payload) {
                        is OfflineObservationPayload.PhaseOnly -> OfflineObservationPacket.Phase(update.observation.ordinal, payload.phase)
                        is OfflineObservationPayload.Display -> OfflineObservationPacket.Display(update.observation.ordinal, WeatherLiveSearchSnapshot.encode(payload.frame))
                    }
                }

                is OfflineObservationPoll.Drained -> {
                    OfflineObservationPacket.Drained(update.through)
                }

                OfflineObservationPoll.Closed -> {
                    OfflineObservationPacket.Closed
                }
            }
        output.write(OfflineObservationWire.encode(packet))
        return packet != OfflineObservationPacket.Closed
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
