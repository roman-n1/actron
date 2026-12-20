package actron.example.weather.app.debug

/** A read-only view of one local offline session. The source and queue have no reference to it. */
internal class OfflineWeatherObservationView {
    private var acknowledged = 0L
    private var missed = 0L
    private var last: OfflineSearchPhase? = null
    private var ended = false

    val status: OfflineObservationViewStatus
        get() {
            if (ended) return OfflineObservationViewStatus.Disconnected
            val phase = last ?: return OfflineObservationViewStatus.Waiting
            return OfflineObservationViewStatus.Following(phase, missed)
        }

    fun accept(update: OfflineObservationPoll) {
        if (ended) return
        when (update) {
            is OfflineObservationPoll.Drained -> {
                val tail = update.through - acknowledged
                if (tail > 0) {
                    missed += tail
                    acknowledged = update.through
                }
            }

            OfflineObservationPoll.Closed -> {
                ended = true
                last = null
            }

            is OfflineObservationPoll.Ready -> {
                val observation = update.observation
                if (observation.ordinal <= acknowledged) return
                missed += observation.ordinal - acknowledged - 1
                acknowledged = observation.ordinal
                last = observation.phase
            }
        }
    }
}

internal sealed interface OfflineObservationViewStatus {
    data object Waiting : OfflineObservationViewStatus

    data class Following(
        val latest: OfflineSearchPhase,
        val missed: Long,
    ) : OfflineObservationViewStatus

    data object Disconnected : OfflineObservationViewStatus
}
