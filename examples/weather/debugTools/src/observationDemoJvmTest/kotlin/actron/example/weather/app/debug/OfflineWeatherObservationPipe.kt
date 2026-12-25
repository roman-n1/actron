package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchState

internal enum class OfflineSearchPhase {
    Idle,
    QueryChanged,
    Debouncing,
    Loading,
    Success,
    Error,
}

internal data class OfflineSearchObservation(
    val ordinal: Long,
    val phase: OfflineSearchPhase,
)

internal sealed interface OfflineObservationPoll {
    data class Ready(
        val observation: OfflineSearchObservation,
    ) : OfflineObservationPoll

    data class Drained(
        val through: Long,
    ) : OfflineObservationPoll

    data object Closed : OfflineObservationPoll
}

/** Ordered observations retain the waiting sequence; latest snapshots replace an unseen phase. */
internal enum class OfflineObservationDelivery {
    Ordered,
    LatestSnapshot,
}

/** A local proof for a forward-only simulator. This is not a HistoryTimeline subscriber or a network protocol. */
internal class OfflineWeatherObservationPipe(
    private val capacity: Int,
    private val delivery: OfflineObservationDelivery = OfflineObservationDelivery.Ordered,
) : AutoCloseable {
    init {
        require(capacity in 1..128)
        require(delivery != OfflineObservationDelivery.LatestSnapshot || capacity == 1)
    }

    private val pending = ArrayDeque<OfflineSearchObservation>()
    private var count = 0L
    private var dropped = 0L
    private var closed = false

    @get:Synchronized
    val droppedCount: Long get() = dropped

    /** This critical section never waits for space, calls the viewer or performs I/O. */
    fun observe(state: CitySearchState) = offerPhase(state.offlinePhase())

    @Synchronized
    fun offerPhase(phase: OfflineSearchPhase) {
        if (closed) return
        val ordinal = ++count
        if (pending.size == capacity) {
            dropped++
            when (delivery) {
                OfflineObservationDelivery.Ordered -> return
                OfflineObservationDelivery.LatestSnapshot -> pending.removeFirst()
            }
        }
        pending.addLast(OfflineSearchObservation(ordinal, phase))
    }

    @Synchronized
    fun poll(): OfflineObservationPoll =
        when {
            closed -> OfflineObservationPoll.Closed
            pending.isEmpty() -> OfflineObservationPoll.Drained(count)
            else -> OfflineObservationPoll.Ready(pending.removeFirst())
        }

    @Synchronized
    override fun close() {
        closed = true
        pending.clear()
    }
}

internal fun CitySearchState.offlinePhase(): OfflineSearchPhase =
    when (this) {
        is CitySearchState.Idle -> OfflineSearchPhase.Idle
        is CitySearchState.QueryChanged -> OfflineSearchPhase.QueryChanged
        is CitySearchState.Debouncing -> OfflineSearchPhase.Debouncing
        is CitySearchState.Loading -> OfflineSearchPhase.Loading
        is CitySearchState.Success -> OfflineSearchPhase.Success
        is CitySearchState.Error -> OfflineSearchPhase.Error
    }
