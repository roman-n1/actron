package actron.developer.session

import actron.developer.action.ActionReply
import actron.developer.action.ProtectedActionSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket

/** Checkout-only mutual TLS provider. Network I/O is outside the common session lock. */
internal object ProtectedReadStream {
    private const val READ_TIMEOUT_MS = 5_000
    private const val OWNER_POLL_MS = 100
    private const val OWNER_TIMEOUT_SECONDS = 35L
    private const val WRITE_TIMEOUT_SECONDS = 5L

    fun <R : Any> serve(
        socket: SSLSocket,
        clientProvider: Boolean,
        open: () -> ReadOnlyMessageSession<R>,
        approve: (R) -> Boolean,
        idleTimeoutMillis: Int = READ_TIMEOUT_MS,
        actions: ProtectedActionSession = ProtectedActionSession(),
        writeObservation: (DataOutputStream, ByteArray) -> Unit,
    ) {
        require(idleTimeoutMillis in READ_TIMEOUT_MS..60_000)
        socket.use {
            authenticate(socket, clientProvider)
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            val watchdog: ScheduledExecutorService = requireNotNull(Executors.newSingleThreadScheduledExecutor())
            try {
                open().use { session ->
                    serveSession(socket, session, input, output, watchdog, approve, idleTimeoutMillis, actions, writeObservation)
                }
            } finally {
                actions.close()
                watchdog.shutdownNow()
            }
        }
    }

    private fun authenticate(
        socket: SSLSocket,
        clientProvider: Boolean,
    ) {
        require(socket.inetAddress.isLoopbackAddress)
        require(socket.useClientMode == clientProvider)
        if (!clientProvider) require(socket.needClientAuth)
        socket.soTimeout = READ_TIMEOUT_MS
        socket.startHandshake()
        val tls: SSLSession = socket.session
        check(tls.peerCertificates.isNotEmpty())
        check(requireNotNull(tls.localCertificates).isNotEmpty())
    }

    private fun <R : Any> serveSession(
        socket: SSLSocket,
        session: ReadOnlyMessageSession<R>,
        input: DataInputStream,
        output: DataOutputStream,
        watchdog: ScheduledExecutorService,
        approve: (R) -> Boolean,
        idleTimeoutMillis: Int,
        actions: ProtectedActionSession,
        writeObservation: (DataOutputStream, ByteArray) -> Unit,
    ) {
        val write = StreamReplyWriter(socket, output, watchdog)
        val version = ByteArray(ReadSessionControl.VERSION_REQUEST_BYTES)
        input.readFully(version)
        val selectedVersion = ReadSessionControl.decodeVersion(version)
        actions.negotiated(selectedVersion)
        if (!write.control(session.receive(version))) return
        val pending = session.pendingRequest
        check(pending is ReadSessionConsent.Pending)
        val decision = waitForOwner(socket, input) { approve(pending.request) }
        if (decision == OwnerWait.Disconnected) return
        if (decision == OwnerWait.InvalidDemand) throw IOException("Read demand before owner approval")
        val reply = session.decide(pending.request, decision == OwnerWait.Allowed)
        if (reply !is ReadOwnerDecision.Respond || !write.control(reply.reply)) return
        socket.soTimeout = idleTimeoutMillis
        while (true) {
            val demand = input.read()
            if (demand == -1) return
            if (demand == ReadSessionControl.NEXT_CODE || selectedVersion != 4 || !actions.enabled) {
                if (!write.observation(session.receive(byteArrayOf(demand.toByte())), writeObservation)) return
            } else {
                val prepare = actions.prepare(demand, input)
                if (!waitAction(socket, input, actions, prepare, write, writeObservation)) return
                socket.soTimeout = idleTimeoutMillis
            }
        }
    }

    /** One outstanding demand. Observe EOF/unsolicited input while the application prepares;
     * invalidate authority before interrupting the worker, even if its decoder ignores interruption. */
    private fun waitAction(
        socket: SSLSocket,
        input: DataInputStream,
        actions: ProtectedActionSession,
        prepare: () -> ActionReply,
        write: StreamReplyWriter,
        writeObservation: (DataOutputStream, ByteArray) -> Unit,
    ): Boolean {
        val task: FutureTask<ActionReply> = FutureTask(Callable<ActionReply> { prepare() })
        Thread(task, "actron-local-action-preparation").apply { isDaemon = true }.start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(OWNER_TIMEOUT_SECONDS)
        socket.soTimeout = OWNER_POLL_MS
        try {
            while (!task.isDone) {
                if (System.nanoTime() >= deadline) {
                    actions.close()
                    return false
                }
                try {
                    // EOF or pipelined input is terminal before cancelling preparation.
                    input.read()
                    actions.close()
                    return false
                } catch (_: SocketTimeoutException) {
                    // Keep the connection under observation during preparation.
                }
            }
            val result = requireNotNull(task.get())
            val selected = actions.select(result).toString().encodeToByteArray()
            return try {
                actions.witnessBeforeWireWrite()
                write.observation(ReadSessionReply.Frame(selected), writeObservation)
            } finally {
                actions.sent()
            }
        } finally {
            if (!task.isDone) {
                actions.close()
                task.cancel(true)
            }
        }
    }

    /** The callback may wait for local UI, but cannot publish an attachment itself. */
    private fun waitForOwner(
        socket: SSLSocket,
        input: DataInputStream,
        approve: () -> Boolean,
    ): OwnerWait {
        val task: FutureTask<Boolean> = FutureTask(Callable { approve() })
        Thread(task, "actron-local-owner-decision").apply { isDaemon = true }.start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(OWNER_TIMEOUT_SECONDS)
        socket.soTimeout = OWNER_POLL_MS
        try {
            while (!task.isDone) {
                if (System.nanoTime() >= deadline) return OwnerWait.Denied
                try {
                    return if (input.read() == -1) OwnerWait.Disconnected else OwnerWait.InvalidDemand
                } catch (_: SocketTimeoutException) {
                    // The client has not sent a message; keep waiting for the local owner.
                }
            }
            return if (requireNotNull(task.get())) OwnerWait.Allowed else OwnerWait.Denied
        } finally {
            task.cancel(true)
            socket.soTimeout = READ_TIMEOUT_MS
        }
    }

    private enum class OwnerWait { Allowed, Denied, Disconnected, InvalidDemand }

    private class StreamReplyWriter(
        private val socket: SSLSocket,
        private val output: DataOutputStream,
        private val watchdog: ScheduledExecutorService,
    ) {
        fun control(reply: ReadSessionReply): Boolean = send(reply) { bytes -> output.write(bytes) }

        fun observation(
            reply: ReadSessionReply,
            write: (DataOutputStream, ByteArray) -> Unit,
        ): Boolean = send(reply) { bytes -> write(output, bytes) }

        private fun send(
            reply: ReadSessionReply,
            write: (ByteArray) -> Unit,
        ): Boolean {
            val deadline: ScheduledFuture<Unit> =
                requireNotNull(
                    watchdog.schedule(
                        Callable {
                            // Deadline is an abort, not a graceful TLS close-notify.
                            socket.setSoLinger(true, 0)
                            socket.close()
                            Unit
                        },
                        WRITE_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS,
                    ),
                )
            try {
                return when (reply) {
                    is ReadSessionReply.Frame -> {
                        write(reply.bytes)
                        output.flush()
                        true
                    }

                    is ReadSessionReply.FinalFrame -> {
                        write(reply.bytes)
                        output.flush()
                        false
                    }

                    ReadSessionReply.Closed -> {
                        throw IOException("Invalid read-only session request")
                    }
                }
            } finally {
                deadline.cancel(false)
            }
        }
    }
}
