package actron.example.weather.app.debug

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout

/** Local owner control for one reverse-tunnel connection, independent of the viewer protocol. */
internal class ProtectedOwnerConsent : AutoCloseable {
    private val current = MutableStateFlow<ProtectedOwnerStatus>(ProtectedOwnerStatus.Ready)
    val status = current.asStateFlow()

    @Synchronized
    fun connect(): Boolean {
        if (current.value != ProtectedOwnerStatus.Ready) return false
        current.value = ProtectedOwnerStatus.Connecting
        return true
    }

    suspend fun await(request: OfflineViewerRequest): Boolean =
        try {
            withTimeout(30_000) { beginRequest(request).await() }
        } catch (_: TimeoutCancellationException) {
            decide(request, false)
            false
        }

    @Synchronized
    private fun beginRequest(request: OfflineViewerRequest): CompletableDeferred<Boolean> {
        if (current.value != ProtectedOwnerStatus.Connecting) return CompletableDeferred(false)
        val pending = ProtectedOwnerStatus.Pending(request)
        current.value = pending
        return pending.decision
    }

    @Synchronized
    fun decide(
        request: OfflineViewerRequest,
        allowed: Boolean,
    ) {
        val pending = current.value
        if (pending !is ProtectedOwnerStatus.Pending || pending.request !== request) return
        current.value = if (allowed) ProtectedOwnerStatus.Authorized else ProtectedOwnerStatus.Connecting
        pending.decision.complete(allowed)
    }

    @Synchronized
    fun disconnected() {
        if (current.value != ProtectedOwnerStatus.Closed) finish(ProtectedOwnerStatus.Ready)
    }

    @Synchronized
    override fun close() = finish(ProtectedOwnerStatus.Closed)

    private fun finish(next: ProtectedOwnerStatus) {
        val previous = current.value
        current.value = next
        if (previous is ProtectedOwnerStatus.Pending) previous.decision.complete(false)
    }
}

internal sealed interface ProtectedOwnerStatus {
    data object Ready : ProtectedOwnerStatus

    data object Connecting : ProtectedOwnerStatus

    class Pending(
        val request: OfflineViewerRequest,
    ) : ProtectedOwnerStatus {
        internal val decision = CompletableDeferred<Boolean>()
    }

    data object Authorized : ProtectedOwnerStatus

    data object Closed : ProtectedOwnerStatus
}
