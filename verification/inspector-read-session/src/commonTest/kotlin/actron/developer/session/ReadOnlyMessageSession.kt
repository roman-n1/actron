package actron.developer.session

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Endpoint owns authorization and payloads, never connection state or network I/O. */
internal interface ReadSessionEndpoint<R : Any> {
    fun request(version: Int): ReadSessionRequest<R>

    fun allow(request: R): ReadSessionAttach

    fun cancel(request: R)
}

internal sealed interface ReadSessionRequest<out R : Any> {
    data class Pending<R : Any>(
        val request: R,
    ) : ReadSessionRequest<R>

    data object Denied : ReadSessionRequest<Nothing>
}

internal sealed interface ReadSessionAttach {
    data class Owned(
        val source: ReadSessionSource,
    ) : ReadSessionAttach

    data object Denied : ReadSessionAttach
}

internal interface ReadSessionSource : AutoCloseable {
    /** One bounded demand, no socket operations. */
    fun next(): ReadSessionReply
}

internal sealed interface ReadSessionConsent<out R : Any> {
    data class Pending<R : Any>(
        val request: R,
    ) : ReadSessionConsent<R>

    data object Unavailable : ReadSessionConsent<Nothing>
}

internal sealed interface ReadOwnerDecision {
    data class Respond(
        val reply: ReadSessionReply,
    ) : ReadOwnerDecision

    data object Stale : ReadOwnerDecision
}

internal sealed interface ReadSessionReply {
    data class Frame(
        val bytes: ByteArray,
    ) : ReadSessionReply

    data class FinalFrame(
        val bytes: ByteArray,
    ) : ReadSessionReply

    data object Closed : ReadSessionReply
}

/** One authenticated connection's exact-request, owner-approved, demand-only lifecycle. */
internal class ReadOnlyMessageSession<R : Any>(
    private val endpoint: ReadSessionEndpoint<R>,
) : AutoCloseable {
    private val lock = SynchronizedObject()
    private var state: State<R> = State.Negotiating

    val pendingRequest: ReadSessionConsent<R>
        get() =
            synchronized(lock) {
                when (val current = state) {
                    is State.Pending -> ReadSessionConsent.Pending(current.request)
                    else -> ReadSessionConsent.Unavailable
                }
            }

    fun receive(frame: ByteArray): ReadSessionReply =
        synchronized(lock) {
            when (val current = state) {
                State.Negotiating -> negotiate(frame)
                is State.Pending -> terminate()
                is State.Attached -> read(current.source, frame)
                State.Closed -> ReadSessionReply.Closed
            }
        }

    fun decide(
        request: R,
        allow: Boolean,
    ): ReadOwnerDecision =
        synchronized(lock) {
            val current = state
            if (current !is State.Pending || current.request !== request) return@synchronized ReadOwnerDecision.Stale
            if (!allow) return@synchronized ReadOwnerDecision.Respond(deny())
            val reply =
                when (val attached = endpoint.allow(request)) {
                    is ReadSessionAttach.Owned -> {
                        state = State.Attached(attached.source)
                        admission(ReadSessionControl.ATTACHED_CODE)
                    }

                    ReadSessionAttach.Denied -> {
                        deny()
                    }
                }
            ReadOwnerDecision.Respond(reply)
        }

    override fun close() {
        synchronized(lock) { closeSession() }
    }

    private fun negotiate(frame: ByteArray): ReadSessionReply {
        if (frame.size != ReadSessionControl.VERSION_REQUEST_BYTES) return terminate()
        return when (val result = endpoint.request(ReadSessionControl.decodeVersion(frame))) {
            is ReadSessionRequest.Pending -> {
                state = State.Pending(result.request)
                admission(ReadSessionControl.PENDING_CODE)
            }

            ReadSessionRequest.Denied -> {
                deny()
            }
        }
    }

    private fun read(
        source: ReadSessionSource,
        frame: ByteArray,
    ): ReadSessionReply {
        if (!ReadSessionControl.validNext(frame)) return terminate()
        val reply =
            try {
                source.next()
            } catch (failure: IllegalArgumentException) {
                terminate()
                throw failure
            }
        return when (reply) {
            is ReadSessionReply.Frame -> reply
            is ReadSessionReply.FinalFrame -> terminateWith(reply.bytes)
            ReadSessionReply.Closed -> terminate()
        }
    }

    private fun deny(): ReadSessionReply = terminateWith(byteArrayOf(ReadSessionControl.DENIED_CODE.toByte()))

    private fun admission(code: Int): ReadSessionReply = ReadSessionReply.Frame(byteArrayOf(code.toByte()))

    private fun terminate(): ReadSessionReply {
        closeSession()
        return ReadSessionReply.Closed
    }

    private fun terminateWith(bytes: ByteArray): ReadSessionReply {
        closeSession()
        return ReadSessionReply.FinalFrame(bytes)
    }

    private fun closeSession() {
        val current = state
        state = State.Closed
        when (current) {
            is State.Pending -> endpoint.cancel(current.request)
            is State.Attached -> current.source.close()
            else -> Unit
        }
    }

    private sealed interface State<out R : Any> {
        data object Negotiating : State<Nothing>

        data class Pending<R : Any>(
            val request: R,
        ) : State<R>

        data class Attached(
            val source: ReadSessionSource,
        ) : State<Nothing>

        data object Closed : State<Nothing>
    }
}
