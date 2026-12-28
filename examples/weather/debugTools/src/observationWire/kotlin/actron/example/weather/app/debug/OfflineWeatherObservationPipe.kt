package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchState
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal sealed interface OfflineObservationPayload {
    val phase: OfflineSearchPhase

    data class PhaseOnly(
        override val phase: OfflineSearchPhase,
    ) : OfflineObservationPayload

    data class Display(
        val frame: WeatherRecordingFrame,
    ) : OfflineObservationPayload {
        init {
            require(frame.screen is WeatherDisplay.Search)
        }

        override val phase: OfflineSearchPhase
            get() = (frame.screen as WeatherDisplay.Search).state.offlinePhase()
    }
}

internal data class OfflineSearchObservation(
    val ordinal: Long,
    val payload: OfflineObservationPayload,
) {
    constructor(ordinal: Long, phase: OfflineSearchPhase) : this(ordinal, OfflineObservationPayload.PhaseOnly(phase))

    val phase: OfflineSearchPhase get() = payload.phase
}

internal sealed interface OfflineObservationPoll {
    data class Ready(
        val observation: OfflineSearchObservation,
    ) : OfflineObservationPoll

    data class Drained(
        val through: Long,
    ) : OfflineObservationPoll

    data object Closed : OfflineObservationPoll
}

/** Ordered observations retain the waiting sequence; latest snapshots replace an unseen observation. */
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

    private val lock = SynchronizedObject()
    private val pending = ArrayDeque<OfflineSearchObservation>()
    private var count = 0L
    private var dropped = 0L
    private var closed = false

    val droppedCount: Long get() = synchronized(lock) { dropped }

    /** This critical section never waits for space, calls the viewer or performs I/O. */
    fun observe(state: CitySearchState) = offerPhase(state.offlinePhase())

    fun offerPhase(phase: OfflineSearchPhase) = offer(OfflineObservationPayload.PhaseOnly(phase))

    fun offer(payload: OfflineObservationPayload) =
        synchronized(lock) {
            if (closed) return@synchronized
            val ordinal = ++count
            if (pending.size == capacity) {
                dropped++
                when (delivery) {
                    OfflineObservationDelivery.Ordered -> return@synchronized
                    OfflineObservationDelivery.LatestSnapshot -> pending.removeFirst()
                }
            }
            pending.addLast(OfflineSearchObservation(ordinal, payload))
        }

    fun poll(): OfflineObservationPoll =
        synchronized(lock) {
            when {
                closed -> OfflineObservationPoll.Closed
                pending.isEmpty() -> OfflineObservationPoll.Drained(count)
                else -> OfflineObservationPoll.Ready(pending.removeFirst())
            }
        }

    override fun close() =
        synchronized(lock) {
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
