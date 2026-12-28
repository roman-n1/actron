package actron.example.weather.app.debug

/** A read-only view of one local offline session. The source and queue have no reference to it. */
internal class OfflineWeatherObservationView {
    private var acknowledged = 0L
    private var missed = 0L
    var status: OfflineObservationViewStatus = OfflineObservationViewStatus.Waiting
        private set

    fun accept(update: OfflineObservationPoll) {
        if (status == OfflineObservationViewStatus.Disconnected) return
        when (update) {
            is OfflineObservationPoll.Drained -> {
                val tail = update.through - acknowledged
                if (tail > 0) {
                    missed += tail
                    acknowledged = update.through
                    val displayed = status
                    if (displayed is OfflineObservationViewStatus.Following) status = displayed.copy(missed = missed)
                }
            }

            OfflineObservationPoll.Closed -> {
                status = OfflineObservationViewStatus.Disconnected
            }

            is OfflineObservationPoll.Ready -> {
                val observation = update.observation
                if (observation.ordinal <= acknowledged) return
                missed += observation.ordinal - acknowledged - 1
                acknowledged = observation.ordinal
                status = OfflineObservationViewStatus.Following(observation.phase, missed)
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
