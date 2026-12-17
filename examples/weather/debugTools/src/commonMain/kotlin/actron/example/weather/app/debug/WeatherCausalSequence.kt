package actron.example.weather.app.debug

import actron.core.Action
import actron.core.InputAttribution
import actron.diagnostics.CausalTraceEvent
import actron.diagnostics.CausalTraceHub
import actron.diagnostics.TraceOrigin
import actron.observability.StoreInstanceId
import actron.statechart.machine.MachineInput
import actron.timetravel.HistoryEntry

internal sealed interface WeatherCausalSequence {
    data object Unavailable : WeatherCausalSequence

    data class Available(
        val participants: List<String>,
        val rows: List<WeatherCausalRow>,
    ) : WeatherCausalSequence
}

internal sealed interface WeatherCausalRoute {
    data class Local(
        val column: Int,
    ) : WeatherCausalRoute

    data class Linked(
        val from: Int,
        val to: Int,
    ) : WeatherCausalRoute

    data class Gap(
        val to: Int,
    ) : WeatherCausalRoute
}

internal data class WeatherCausalRow(
    val sequence: Long,
    val label: String,
    val route: WeatherCausalRoute,
    val entryId: Long,
)

/** Only the navigation index is stored here; causal metadata and retention belong to the hub. */
internal class WeatherCausalHistory(
    private val capacity: Int,
) {
    val hub = CausalTraceHub(capacity)
    private val byEntry = linkedMapOf<Long, Pair<StoreInstanceId, InputAttribution>>()

    fun correlate(
        entryId: Long,
        store: StoreInstanceId,
        input: InputAttribution,
    ) {
        input.correlate { byEntry[entryId] = store to it }
        if (byEntry.size > capacity) byEntry.remove(byEntry.keys.first())
    }

    fun sequence(
        entries: List<HistoryEntry<WeatherHistoryFrame>>,
        selectedId: Long,
    ): WeatherCausalSequence {
        val key = byEntry[selectedId] ?: return WeatherCausalSequence.Unavailable
        val snapshot = hub.snapshot()
        val selected = snapshot.firstOrNull { it.origin.key() == key } ?: return WeatherCausalSequence.Unavailable
        if (entries.none { it.id == selectedId }) return WeatherCausalSequence.Unavailable
        val timelineByCause = linkedMapOf<Pair<StoreInstanceId, InputAttribution>, HistoryEntry<WeatherHistoryFrame>>()
        for (entry in entries) {
            val cause = byEntry[entry.id] ?: continue
            timelineByCause[cause] = entry
        }
        return projectWeatherCausalSequence(snapshot, selected, timelineByCause)
    }
}

/** A bridge role ID is local to a group. Prefixing both ends makes it session-unique. */
internal class WeatherTraceGroup(
    private val instance: Long,
) {
    fun store(role: StoreInstanceId): StoreInstanceId = StoreInstanceId("${role.value}#$instance")

    fun <A : Action> input(input: MachineInput<A>): MachineInput<A> =
        when (input) {
            is MachineInput.BridgeReceived -> input.copy(message = input.message.copy(from = store(input.message.from)))
            else -> input
        }
}

private fun TraceOrigin.key() = store to input

private fun projectWeatherCausalSequence(
    snapshot: List<CausalTraceEvent>,
    selected: CausalTraceEvent,
    timeline: Map<Pair<StoreInstanceId, InputAttribution>, HistoryEntry<WeatherHistoryFrame>>,
): WeatherCausalSequence.Available {
    val events = snapshot.filter { it.root == selected.root && it.origin.key() in timeline }.sortedBy { it.origin.sequence }
    val observed = events.map { it.origin }.toSet()
    val participants = events.map { it.origin.store }.distinct()
    val columns = participants.withIndex().associate { it.value to it.index }
    val rows =
        events.map { event ->
            val to = columns.getValue(event.origin.store)
            val parent = event.parent
            val route =
                when {
                    parent is TraceOrigin && parent in observed -> WeatherCausalRoute.Linked(columns.getValue(parent.store), to)
                    parent is TraceOrigin || event.incomplete -> WeatherCausalRoute.Gap(to)
                    else -> WeatherCausalRoute.Local(to)
                }
            val entry = timeline.getValue(event.origin.key())
            WeatherCausalRow(
                sequence = event.origin.sequence,
                label = "#${event.origin.sequence} ${entry.details.input} · ${event.outcome}",
                route = route,
                entryId = entry.id,
            )
        }
    return WeatherCausalSequence.Available(participants.map { it.value }, rows)
}
