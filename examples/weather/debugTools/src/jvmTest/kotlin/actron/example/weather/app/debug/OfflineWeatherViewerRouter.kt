package actron.example.weather.app.debug

/** Test fixture. Each attachment owns its queue and view; the Store owns this stable reducer. */
internal class OfflineWeatherViewerRouter {
    private var latest: Latest = Latest.NotObserved
    private var slot: Slot = Slot.Detached
    private var consent: Consent = Consent.None
    private var ended = false

    @Synchronized
    fun observe(phase: OfflineSearchPhase) {
        if (ended) return
        latest = Latest.Observed(phase)
        val current = slot
        if (current is Slot.Attached) current.queue.offerPhase(phase)
    }

    /** Negotiation alone cannot expose data or displace an existing viewer. */
    @Synchronized
    fun requestAttach(protocolVersion: Int): OfflineViewerRequestResult {
        if (ended) return OfflineViewerRequestResult.Closed
        if (protocolVersion != SUPPORTED_PROTOCOL_VERSION) return OfflineViewerRequestResult.UnsupportedVersion
        if (consent is Consent.Pending) return OfflineViewerRequestResult.Busy
        val request = OfflineViewerRequest()
        consent = Consent.Pending(request)
        return OfflineViewerRequestResult.Pending(request)
    }

    @Synchronized
    fun cancel(request: OfflineViewerRequest) {
        val current = consent
        if (current is Consent.Pending && current.request === request) consent = Consent.None
    }

    /** The local owner approves the exact pending request, once, on this session. */
    @Synchronized
    fun allow(request: OfflineViewerRequest): OfflineViewerAttachResult {
        val current = consent
        if (ended || current !is Consent.Pending || current.request !== request) return OfflineViewerAttachResult.Denied
        consent = Consent.None
        detachCurrent()
        val key = OfflineViewerAttachment()
        val queue = OfflineWeatherObservationPipe(1)
        val baseline = latest
        if (baseline is Latest.Observed) queue.offerPhase(baseline.phase)
        slot = Slot.Attached(key, queue, OfflineWeatherObservationView())
        return OfflineViewerAttachResult.Attached(key)
    }

    @Synchronized
    fun detach(key: OfflineViewerAttachment) {
        val current = slot
        if (current is Slot.Attached && current.key === key) detachCurrent()
    }

    @Synchronized
    fun poll(key: OfflineViewerAttachment): OfflineViewerDelivery {
        val current = slot
        val update =
            if (current is Slot.Attached && current.key === key) {
                current.queue.poll()
            } else {
                OfflineObservationPoll.Closed
            }
        return OfflineViewerDelivery(key, update)
    }

    @Synchronized
    fun present(delivery: OfflineViewerDelivery) {
        val current = slot
        if (current is Slot.Attached && current.key === delivery.key) current.view.accept(delivery.update)
    }

    @Synchronized
    fun status(key: OfflineViewerAttachment): OfflineObservationViewStatus {
        val current = slot
        return if (current is Slot.Attached && current.key === key) {
            current.view.status
        } else {
            OfflineObservationViewStatus.Disconnected
        }
    }

    @Synchronized
    fun close() {
        ended = true
        detachCurrent()
        latest = Latest.NotObserved
        consent = Consent.None
    }

    private fun detachCurrent() {
        val current = slot
        if (current is Slot.Attached) current.queue.close()
        slot = Slot.Detached
    }

    private sealed interface Consent {
        data object None : Consent

        data class Pending(
            val request: OfflineViewerRequest,
        ) : Consent
    }

    private sealed interface Latest {
        data object NotObserved : Latest

        data class Observed(
            val phase: OfflineSearchPhase,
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
        const val SUPPORTED_PROTOCOL_VERSION = 1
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
