package actron.example.weather.app.debug

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * One authenticated message-oriented transport's read-only session.
 * The transport must authenticate its peer before construction, reject non-binary
 * messages and call close on disconnect. The owner decision is a separate local API.
 */
internal class OfflineWeatherMessageSession(
    private val router: OfflineWeatherViewerRouter,
) : AutoCloseable {
    private val lock = SynchronizedObject()
    private var state: State = State.Negotiating

    val pendingRequest: OfflineMessageConsent
        get() =
            synchronized(lock) {
                when (val current = state) {
                    is State.Pending -> OfflineMessageConsent.Pending(current.request)
                    else -> OfflineMessageConsent.Unavailable
                }
            }

    /** At most one bounded response per binary message; no spontaneous push. */
    fun receive(frame: ByteArray): OfflineMessageReply =
        synchronized(lock) {
            when (val current = state) {
                State.Negotiating -> negotiate(frame)
                is State.Pending -> terminate()
                is State.Attached -> read(current.key, frame)
                State.Closed -> OfflineMessageReply.Closed
            }
        }

    /** A stale decision must not authorize or cancel another connection. */
    fun decide(
        request: OfflineViewerRequest,
        allow: Boolean,
    ): OfflineOwnerDecision =
        synchronized(lock) {
            val current = state
            if (current !is State.Pending || current.request !== request) return@synchronized OfflineOwnerDecision.Stale
            if (!allow) return@synchronized OfflineOwnerDecision.Respond(deny())
            val reply =
                when (val attached = router.allow(request)) {
                    is OfflineViewerAttachResult.Attached -> {
                        state = State.Attached(attached.key)
                        admission(OfflineViewerAdmissionSignal.Attached)
                    }

                    OfflineViewerAttachResult.Denied -> {
                        deny()
                    }
                }
            OfflineOwnerDecision.Respond(reply)
        }

    override fun close() {
        synchronized(lock) { closeSession() }
    }

    private fun negotiate(frame: ByteArray): OfflineMessageReply {
        if (frame.size != OfflineObservationControlWire.VERSION_REQUEST_BYTES) return terminate()
        return when (val result = router.requestAttach(OfflineObservationControlWire.decodeVersionRequest(frame))) {
            is OfflineViewerRequestResult.Pending -> {
                state = State.Pending(result.request)
                admission(OfflineViewerAdmissionSignal.Pending)
            }

            else -> {
                deny()
            }
        }
    }

    private fun read(
        key: OfflineViewerAttachment,
        frame: ByteArray,
    ): OfflineMessageReply {
        try {
            OfflineObservationControlWire.requireNext(frame)
        } catch (_: IllegalArgumentException) {
            return terminate()
        }
        // Poll releases the router lock before redacted encoding or network delivery.
        val packet: OfflineObservationPacket
        val bytes =
            try {
                packet =
                    when (val update = router.poll(key).update) {
                        is OfflineObservationPoll.Ready -> {
                            val observation = update.observation
                            when (val payload = observation.payload) {
                                is OfflineObservationPayload.PhaseOnly -> {
                                    OfflineObservationPacket.Phase(observation.ordinal, payload.phase)
                                }

                                is OfflineObservationPayload.Display -> {
                                    OfflineObservationPacket.Display(observation.ordinal, WeatherLiveSearchSnapshot.encode(payload.frame))
                                }
                            }
                        }

                        is OfflineObservationPoll.Drained -> {
                            OfflineObservationPacket.Drained(update.through)
                        }

                        OfflineObservationPoll.Closed -> {
                            OfflineObservationPacket.Closed
                        }
                    }
                OfflineObservationWire.encode(packet)
            } catch (failure: IllegalArgumentException) {
                terminate()
                throw failure
            }
        return if (packet == OfflineObservationPacket.Closed) {
            terminateWith(bytes)
        } else {
            OfflineMessageReply.Frame(bytes)
        }
    }

    private fun deny(): OfflineMessageReply = terminateWith(OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Denied))

    private fun admission(signal: OfflineViewerAdmissionSignal): OfflineMessageReply = OfflineMessageReply.Frame(OfflineObservationControlWire.encodeAdmission(signal))

    private fun terminate(): OfflineMessageReply {
        closeSession()
        return OfflineMessageReply.Closed
    }

    private fun terminateWith(bytes: ByteArray): OfflineMessageReply {
        closeSession()
        return OfflineMessageReply.FinalFrame(bytes)
    }

    private fun closeSession() {
        when (val current = state) {
            is State.Pending -> router.cancel(current.request)
            is State.Attached -> router.detach(current.key)
            else -> Unit
        }
        state = State.Closed
    }

    private sealed interface State {
        data object Negotiating : State

        data class Pending(
            val request: OfflineViewerRequest,
        ) : State

        data class Attached(
            val key: OfflineViewerAttachment,
        ) : State

        data object Closed : State
    }
}

internal sealed interface OfflineMessageConsent {
    data class Pending(
        val request: OfflineViewerRequest,
    ) : OfflineMessageConsent

    data object Unavailable : OfflineMessageConsent
}

internal sealed interface OfflineOwnerDecision {
    data class Respond(
        val reply: OfflineMessageReply,
    ) : OfflineOwnerDecision

    data object Stale : OfflineOwnerDecision
}

internal sealed interface OfflineMessageReply {
    data class Frame(
        val bytes: ByteArray,
    ) : OfflineMessageReply

    data class FinalFrame(
        val bytes: ByteArray,
    ) : OfflineMessageReply

    data object Closed : OfflineMessageReply
}
