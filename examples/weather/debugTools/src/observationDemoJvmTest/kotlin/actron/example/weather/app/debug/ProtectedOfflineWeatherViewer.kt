package actron.example.weather.app.debug

import actron.developer.session.ProtectedReadStream
import java.io.DataInputStream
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
    ) = ProtectedReadStream.serve(socket, clientProvider, { OfflineWeatherMessageSession(router) }, approve) { output, bytes ->
        output.write(bytes)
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
