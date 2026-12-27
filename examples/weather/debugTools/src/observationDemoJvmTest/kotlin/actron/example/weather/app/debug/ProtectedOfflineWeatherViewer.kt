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
            when (val admission = router.requestAttach(input.readInt())) {
                is OfflineViewerRequestResult.Pending -> servePending(admission.request, router, input, output, approve)
                else -> output.writeByte(DENIED)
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
            output.writeByte(PENDING)
            if (!approve(request)) {
                output.writeByte(DENIED)
                return
            }
            when (val attached = router.allow(request)) {
                is OfflineViewerAttachResult.Attached -> serveAttached(attached.key, router, input, output)
                OfflineViewerAttachResult.Denied -> output.writeByte(DENIED)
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
            output.writeByte(ATTACHED)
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
    ): Boolean =
        when (update) {
            is OfflineObservationPoll.Ready -> {
                when (val payload = update.observation.payload) {
                    is OfflineObservationPayload.PhaseOnly -> {
                        output.writeByte(READY)
                        output.writeLong(update.observation.ordinal)
                        output.writeByte(phaseCode(payload.phase))
                    }

                    is OfflineObservationPayload.Display -> {
                        val bytes = WeatherLiveSearchSnapshot.encode(payload.frame)
                        output.writeByte(DISPLAY_READY)
                        output.writeLong(update.observation.ordinal)
                        output.writeInt(bytes.size)
                        output.write(bytes)
                    }
                }
                true
            }

            is OfflineObservationPoll.Drained -> {
                output.writeByte(DRAINED)
                output.writeLong(update.through)
                true
            }

            OfflineObservationPoll.Closed -> {
                output.writeByte(CLOSED)
                false
            }
        }

    private fun phaseCode(phase: OfflineSearchPhase): Int =
        when (phase) {
            OfflineSearchPhase.Idle -> 1
            OfflineSearchPhase.QueryChanged -> 2
            OfflineSearchPhase.Debouncing -> 3
            OfflineSearchPhase.Loading -> 4
            OfflineSearchPhase.Success -> 5
            OfflineSearchPhase.Error -> 6
        }

    fun readObservation(
        input: DataInputStream,
        mode: OfflineObservationMode = OfflineObservationMode.Phase,
    ): OfflineObservationPoll =
        when (input.readUnsignedByte()) {
            READY -> {
                require(mode == OfflineObservationMode.Phase) { "Unexpected phase frame" }
                OfflineObservationPoll.Ready(OfflineSearchObservation(input.readLong(), readPhase(input)))
            }

            DISPLAY_READY -> {
                require(mode == OfflineObservationMode.Display) { "Unexpected display frame" }
                val ordinal = input.readLong()
                val size = input.readInt()
                require(size in 1..WeatherLiveSearchSnapshot.MAX_BYTES) { "Invalid display frame size" }
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val frame = WeatherLiveSearchSnapshot.decode(bytes)
                OfflineObservationPoll.Ready(OfflineSearchObservation(ordinal, OfflineObservationPayload.Display(frame)))
            }

            DRAINED -> {
                OfflineObservationPoll.Drained(input.readLong())
            }

            CLOSED -> {
                OfflineObservationPoll.Closed
            }

            else -> {
                throw IOException("Unknown synthetic viewer frame")
            }
        }

    private fun readPhase(input: DataInputStream): OfflineSearchPhase =
        when (input.readUnsignedByte()) {
            1 -> OfflineSearchPhase.Idle
            2 -> OfflineSearchPhase.QueryChanged
            3 -> OfflineSearchPhase.Debouncing
            4 -> OfflineSearchPhase.Loading
            5 -> OfflineSearchPhase.Success
            6 -> OfflineSearchPhase.Error
            else -> throw IOException("Unknown synthetic phase")
        }

    const val NEXT = 1
    private const val DENIED = 0
    const val PENDING = 1
    const val ATTACHED = 2
    private const val READY = 3
    private const val DRAINED = 4
    private const val CLOSED = 5
    private const val DISPLAY_READY = 6
}
