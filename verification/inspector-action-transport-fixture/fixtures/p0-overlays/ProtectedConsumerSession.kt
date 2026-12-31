package actron.developer.inspector

import actron.developer.action.ProtectedActionSession
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** Owns one loopback connection, its independent local decision and the selected attachments. */
internal class ProtectedConsumerSession(
    context: SSLContext,
    private val acquireGroup: () -> OwnerApprovedMetadataGroup,
    onPending: (String) -> Unit,
    private val onFinished: () -> Unit = {},
    private val actions: ProtectedActionSession = ProtectedActionSession(),
) : AutoCloseable {
    private val approval = ExactLocalConsent(onPending)
    private val ready = CompletableFuture<Boolean>()
    private val connection = AtomicReference<Connection>(Connection.Waiting)
    private val grants = AtomicReference<Grant>(Grant.Empty)
    private val listener = context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) as SSLServerSocket
    private val worker = FutureTask<Unit>(::serve)

    val port: Int get() = listener.localPort

    init {
        listener.needClientAuth = true
        listener.enabledProtocols = arrayOf("TLSv1.3")
        listener.soTimeout = 30_000
        Thread(worker, "actron-protected-consumer").start()
    }

    private fun serve() {
        try {
            val socket = listener.accept() as SSLSocket
            if (!connection.compareAndSet(Connection.Waiting, Connection.Accepted(socket))) {
                socket.close()
                return
            }
            ProtectedMetadataGroupReadStream.serve(socket, approve = { approval.await() }, ownerGrant = ::attach, actions = actions)
        } catch (_: IOException) {
            // Refused peer, malformed message or closed local connection; no owner data logged.
        } finally {
            revokeAll()
            closeTransport()
            onFinished()
        }
    }

    fun grant(token: String): Boolean {
        if (!approval.decide(token, true)) return false
        return try {
            requireNotNull(ready.get(5, TimeUnit.SECONDS))
        } catch (_: TimeoutException) {
            cancelGrant()
            false
        } catch (_: InterruptedException) {
            try {
                cancelGrant()
            } finally {
                Thread.currentThread().interrupt()
            }
            false
        }
    }

    private fun cancelGrant() {
        // The local owner must not return Disconnected while a delayed acquisition can publish.
        revokeAll()
        closeTransport()
    }

    fun deny(token: String): Boolean = approval.decide(token, false)

    fun ownerGrantWrite(instance: String): Int = actions.ownerGrant(instance)

    fun ownerRevokeWrite() {
        if (actions.ownerRevokeWrite()) closeTransport()
    }

    fun revoke(instance: String) {
        if (actions.ownerRevokeRead(instance)) closeTransport()
        val current: Grant = requireNotNull(grants.get())
        // A terminal peer can disconnect before its local UI notification is processed.
        if (current is Grant.Attached) current.group.revoke(instance)
    }

    private fun attach(): MetadataOwnerGrant {
        if (grants.get() == Grant.Closed) return MetadataOwnerGrant.Denied
        // The owner-selected provider atomically acquires or unwinds its attachments.
        val group =
            try {
                acquireGroup()
            } catch (failure: Throwable) {
                ready.completeExceptionally(failure)
                throw failure
            }
        try {
            if (!grants.compareAndSet(Grant.Empty, Grant.Attached(group))) {
                group.close()
                return MetadataOwnerGrant.Denied
            }
            if (actions.negotiatedWrites()) {
                group.onRevoked { instance ->
                    if (actions.ownerRevokeRead(instance)) {
                        // Attachment callback holds its monitor. Abort on a separate local thread,
                        // after the controller's terminal cut, never doing socket I/O here.
                        Thread(::closeTransport, "actron-selected-read-abort").apply { isDaemon = true }.start()
                    }
                }
                val selected = group.discover().map { it.instance }
                actions.witnessBeforeReadPublish()
                actions.readAttached(selected)
            }
            if (!ready.complete(true)) {
                // Both resources belong to this acquisition until publication. Losing to owner
                // revocation is a normal terminal denial, not an exceptional worker failure.
                group.close()
                return MetadataOwnerGrant.Denied
            }
            return MetadataOwnerGrant.Granted(group)
        } catch (failure: Throwable) {
            group.close()
            ready.completeExceptionally(failure)
            throw failure
        }
    }

    /** Revoke access synchronously; socket/worker cleanup may happen on a separate I/O thread. */
    private fun revokeAll() {
        // Complete denial before closing the grant slot. A publisher that loses this one-shot
        // signal must also deny even if its CAS reached the slot before getAndSet.
        actions.close()
        ready.complete(false)
        approval.close()
        val grant: Grant = requireNotNull(grants.getAndSet(Grant.Closed))
        if (grant is Grant.Attached) grant.group.close()
    }

    override fun close() {
        revokeAll()
        closeTransport()
        worker.get(10, TimeUnit.SECONDS)
    }

    private fun closeTransport() {
        actions.close()
        try {
            listener.close()
        } catch (_: IOException) {
            // A terminal listener may already have closed.
        } finally {
            val current: Connection = requireNotNull(connection.getAndSet(Connection.Closed))
            if (current is Connection.Accepted) abort(current.socket)
        }
    }

    private fun abort(socket: SSLSocket) {
        try {
            socket.setSoLinger(true, 0)
            // Owner cancellation is not a graceful TLS shutdown. Stop inbound before close;
            // otherwise close() can wait on a silent peer's close-notify despite SO_LINGER.
            socket.shutdownInput()
        } catch (_: IOException) {
            // A missing close-notify or an already closed peer is normal during an abort.
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
                // The worker may already have finalized the socket.
            }
        }
    }

    private sealed interface Connection {
        data object Waiting : Connection

        data class Accepted(
            val socket: SSLSocket,
        ) : Connection

        data object Closed : Connection
    }

    private sealed interface Grant {
        data object Empty : Grant

        data class Attached(
            val group: OwnerApprovedMetadataGroup,
        ) : Grant

        data object Closed : Grant
    }
}

/** A local token is created only when the authenticated session actually requests consent. */
private class ExactLocalConsent(
    private val onPending: (String) -> Unit,
) : AutoCloseable {
    private val state = AtomicReference<State>(State.Waiting)

    fun await(): Boolean {
        val pending = State.Pending(requireNotNull(UUID.randomUUID()).toString(), CompletableFuture())
        if (!state.compareAndSet(State.Waiting, pending)) return false
        onPending(pending.token)
        return try {
            requireNotNull(pending.answer.get(30, TimeUnit.SECONDS))
        } catch (_: TimeoutException) {
            false
        } finally {
            state.compareAndSet(pending, State.Finished)
        }
    }

    fun decide(
        token: String,
        allowed: Boolean,
    ): Boolean {
        val pending: State = requireNotNull(state.get())
        if (pending !is State.Pending || pending.token != token || !state.compareAndSet(pending, State.Finished)) return false
        return pending.answer.complete(allowed)
    }

    override fun close() {
        val previous: State = requireNotNull(state.getAndSet(State.Finished))
        if (previous is State.Pending) previous.answer.complete(false)
    }

    private sealed interface State {
        data object Waiting : State

        data class Pending(
            val token: String,
            val answer: CompletableFuture<Boolean>,
        ) : State

        data object Finished : State
    }
}
