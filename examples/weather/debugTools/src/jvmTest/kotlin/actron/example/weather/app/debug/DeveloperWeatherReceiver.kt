package actron.example.weather.app.debug

import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One developer-owned session. No code in regular application distributions starts it.
 * The worker may stage an admitted recording; only the owner may take it for display.
 */
internal class DeveloperWeatherReceiver private constructor(
    private val listener: ServerSocket,
    private val grant: RemoteWeatherGrant.Issued,
    private val expires: TimeMark,
) : AutoCloseable {
    private sealed interface State {
        data object Waiting : State

        data object Accepting : State

        data class Reading(
            val socket: Socket,
        ) : State

        data class Ready(
            val recording: RemoteWeatherFrame.Accepted,
        ) : State

        data class Rejected(
            val reason: RemoteWeatherFrame.Rejected,
        ) : State

        data object Closed : State
    }

    private var state: State = State.Waiting
    val port: Int = listener.localPort

    fun copyProof(): ByteArray = grant.copyProof()

    /** Called once on an I/O worker. Closing the session unblocks accept and read. */
    fun receive(onStarted: () -> Unit = {}) {
        if (!begin()) return
        onStarted()
        val frame = readOne()
        finish(frame)
    }

    @Synchronized
    private fun begin(): Boolean {
        if (state != State.Waiting) return false
        state = State.Accepting
        return true
    }

    private fun readOne(): RemoteWeatherFrame =
        try {
            listener.soTimeout = expires.remainingMilliseconds()
            val socket: Socket = listener.accept()
            socket.use {
                if (!register(socket)) {
                    RemoteWeatherFrame.Rejected.Denied
                } else {
                    listener.close()
                    val input = DataInputStream(DeadlineInput(socket, expires))
                    val proof = ByteArray(REMOTE_WEATHER_PROOF_BYTES)
                    input.readFully(proof)
                    grant.receiver.receive(proof, input)
                }
            }
        } catch (_: IOException) {
            RemoteWeatherFrame.Rejected.Incomplete
        } finally {
            listener.close()
        }

    @Synchronized
    private fun register(socket: Socket): Boolean {
        if (state != State.Accepting || expires.hasPassedNow()) return false
        state = State.Reading(socket)
        return true
    }

    @Synchronized
    private fun finish(result: RemoteWeatherFrame) {
        if (state == State.Closed) return
        state =
            when (result) {
                is RemoteWeatherFrame.Accepted -> if (expires.hasPassedNow()) State.Closed else State.Ready(result)
                is RemoteWeatherFrame.Rejected -> State.Rejected(result)
            }
        grant.receiver.revoke()
    }

    /** Consume on the owner's dispatcher, immediately before installing the read-only view. */
    @Synchronized
    fun take(): RemoteWeatherFrame =
        when (val current = state) {
            is State.Ready -> {
                state = State.Closed
                if (expires.hasPassedNow()) RemoteWeatherFrame.Rejected.Denied else current.recording
            }

            is State.Rejected -> {
                state = State.Closed
                current.reason
            }

            else -> {
                RemoteWeatherFrame.Rejected.Denied
            }
        }

    @Synchronized
    override fun close() {
        val current = state
        state = State.Closed
        grant.receiver.revoke()
        try {
            listener.close()
        } finally {
            if (current is State.Reading) current.socket.close()
        }
    }

    companion object {
        fun open(lifetime: Duration = 90.seconds): DeveloperWeatherReceiver {
            require(lifetime > Duration.ZERO && lifetime <= 5.minutes)
            val clock = TimeSource.Monotonic
            val expires = clock.markNow() + lifetime
            val grant = RemoteWeatherGrant.issue(clock, lifetime)
            val listener = ServerSocket()
            try {
                listener.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 1)
                return DeveloperWeatherReceiver(listener, grant, expires)
            } catch (error: IOException) {
                listener.close()
                throw error
            }
        }
    }
}

private fun TimeMark.remainingMilliseconds(): Int {
    val remaining = -elapsedNow()
    if (remaining <= Duration.ZERO) throw SocketTimeoutException()
    return remaining.inWholeMilliseconds.toInt().coerceAtLeast(1)
}

/** A slow peer cannot extend the whole receive by keeping individual reads active. */
private class DeadlineInput(
    private val socket: Socket,
    private val expires: TimeMark,
) : FilterInputStream(socket.getInputStream()) {
    override fun read(): Int {
        socket.soTimeout = expires.remainingMilliseconds()
        return super.read().also { expires.remainingMilliseconds() }
    }

    override fun read(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        socket.soTimeout = expires.remainingMilliseconds()
        return super.read(bytes, offset, length).also { expires.remainingMilliseconds() }
    }
}
