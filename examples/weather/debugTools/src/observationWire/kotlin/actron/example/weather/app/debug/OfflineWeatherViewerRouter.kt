package actron.example.weather.app.debug

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Test fixture. Each attachment owns its queue and view; the Store owns this stable reducer. */
internal class OfflineWeatherViewerRouter(
    private val mode: OfflineObservationMode = OfflineObservationMode.Phase,
) {
    private val lock = SynchronizedObject()
    private var latest: Latest = Latest.NotObserved
    private var slot: Slot = Slot.Detached
    private var admission: Admission = Admission.AcceptingRequests

    fun observe(phase: OfflineSearchPhase) = observe(OfflineObservationPayload.PhaseOnly(phase))

    fun observe(payload: OfflineObservationPayload) =
        synchronized(lock) {
            require(
                when (mode) {
                    OfflineObservationMode.Phase -> payload is OfflineObservationPayload.PhaseOnly
                    OfflineObservationMode.Display -> payload is OfflineObservationPayload.Display
                },
            )
            if (admission == Admission.Closed) return@synchronized
            latest = Latest.Observed(payload)
            val current = slot
            if (current is Slot.Attached) current.queue.offer(payload)
        }

    /** Negotiation alone cannot expose data or displace an existing viewer. */
    fun requestAttach(protocolVersion: Int): OfflineViewerRequestResult =
        synchronized(lock) {
            if (admission == Admission.Closed) return@synchronized OfflineViewerRequestResult.Closed
            if (protocolVersion != mode.version) return@synchronized OfflineViewerRequestResult.UnsupportedVersion
            if (admission is Admission.AwaitingApproval) return@synchronized OfflineViewerRequestResult.Busy
            val request = OfflineViewerRequest()
            admission = Admission.AwaitingApproval(request)
            OfflineViewerRequestResult.Pending(request)
        }

    fun cancel(request: OfflineViewerRequest) =
        synchronized(lock) {
            val current = admission
            if (current is Admission.AwaitingApproval && current.request === request) admission = Admission.AcceptingRequests
        }

    /** The local owner approves the exact pending request, once, on this session. */
    fun allow(request: OfflineViewerRequest): OfflineViewerAttachResult =
        synchronized(lock) {
            val current = admission
            if (current !is Admission.AwaitingApproval || current.request !== request) return@synchronized OfflineViewerAttachResult.Denied
            admission = Admission.AcceptingRequests
            detachCurrent()
            val key = OfflineViewerAttachment()
            // This viewer follows the latest committed observation, not the ordered history.
            val queue = OfflineWeatherObservationPipe(1, OfflineObservationDelivery.LatestSnapshot)
            val baseline = latest
            if (baseline is Latest.Observed) queue.offer(baseline.payload)
            slot = Slot.Attached(key, queue, OfflineWeatherObservationView())
            OfflineViewerAttachResult.Attached(key)
        }

    fun detach(key: OfflineViewerAttachment) =
        synchronized(lock) {
            val current = slot
            if (current is Slot.Attached && current.key === key) detachCurrent()
        }

    fun poll(key: OfflineViewerAttachment): OfflineViewerDelivery =
        synchronized(lock) {
            val current = slot
            val update =
                if (current is Slot.Attached && current.key === key) {
                    current.queue.poll()
                } else {
                    OfflineObservationPoll.Closed
                }
            OfflineViewerDelivery(key, update)
        }

    fun present(delivery: OfflineViewerDelivery) =
        synchronized(lock) {
            val current = slot
            if (current is Slot.Attached && current.key === delivery.key) current.view.accept(delivery.update)
        }

    fun status(key: OfflineViewerAttachment): OfflineObservationViewStatus =
        synchronized(lock) {
            val current = slot
            if (current is Slot.Attached && current.key === key) {
                current.view.status
            } else {
                OfflineObservationViewStatus.Disconnected
            }
        }

    fun close() =
        synchronized(lock) {
            admission = Admission.Closed
            detachCurrent()
            latest = Latest.NotObserved
        }

    private fun detachCurrent() {
        val current = slot
        if (current is Slot.Attached) current.queue.close()
        slot = Slot.Detached
    }

    private sealed interface Admission {
        data object AcceptingRequests : Admission

        data class AwaitingApproval(
            val request: OfflineViewerRequest,
        ) : Admission

        data object Closed : Admission
    }

    private sealed interface Latest {
        data object NotObserved : Latest

        data class Observed(
            val payload: OfflineObservationPayload,
        ) : Latest
    }

    private sealed interface Slot {
        data object Detached : Slot

        data class Attached(
            val key: OfflineViewerAttachment,
            val queue: OfflineWeatherObservationPipe,
            val view: OfflineWeatherObservationView,
        ) : Slot
    }

    companion object {
        val SUPPORTED_PROTOCOL_VERSION: Int get() = OfflineObservationMode.Phase.version
    }
}

internal sealed interface OfflineViewerRequestResult {
    data class Pending(
        val request: OfflineViewerRequest,
    ) : OfflineViewerRequestResult

    data object UnsupportedVersion : OfflineViewerRequestResult

    data object Busy : OfflineViewerRequestResult

    data object Closed : OfflineViewerRequestResult
}

internal class OfflineViewerRequest

internal sealed interface OfflineViewerAttachResult {
    data class Attached(
        val key: OfflineViewerAttachment,
    ) : OfflineViewerAttachResult

    data object Denied : OfflineViewerAttachResult
}

internal class OfflineViewerAttachment

internal data class OfflineViewerDelivery(
    val key: OfflineViewerAttachment,
    val update: OfflineObservationPoll,
)
