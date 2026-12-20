package actron.example.weather.app.debug

/** Test fixture. Each attachment owns its queue and view; the Store owns this stable reducer. */
internal class OfflineWeatherViewerRouter {
    private var latest: Latest = Latest.NotObserved
    private var slot: Slot = Slot.Detached
    private var ended = false

    @Synchronized
    fun observe(phase: OfflineSearchPhase) {
        if (ended) return
        latest = Latest.Observed(phase)
        val current = slot
        if (current is Slot.Attached) current.queue.offerPhase(phase)
    }

    @Synchronized
    fun attach(): OfflineViewerAttachment {
        check(!ended)
        detachCurrent()
        val key = OfflineViewerAttachment()
        val queue = OfflineWeatherObservationPipe(1)
        val baseline = latest
        if (baseline is Latest.Observed) queue.offerPhase(baseline.phase)
        slot = Slot.Attached(key, queue, OfflineWeatherObservationView())
        return key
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
    }

    private fun detachCurrent() {
        val current = slot
        if (current is Slot.Attached) current.queue.close()
        slot = Slot.Detached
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
}

internal class OfflineViewerAttachment

internal data class OfflineViewerDelivery(
    val key: OfflineViewerAttachment,
    val update: OfflineObservationPoll,
)
