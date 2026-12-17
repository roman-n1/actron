package actron.example.weather

import actron.diagnostics.CausalTraceEvent
import actron.diagnostics.TraceOrigin
import actron.diagnostics.TraceParent

/** Test-tool projection of one retained snapshot. Time and definition names never imply an edge. */
internal fun traceSequence(
    snapshot: List<CausalTraceEvent>,
    selected: TraceOrigin,
): List<String> {
    val events = snapshot.associateBy { it.origin }
    if (selected !in events) return listOf("gap: selected event is not retained")

    val byParent = snapshot.groupBy { it.parent }
    val included = mutableSetOf<TraceOrigin>()
    val pending = ArrayDeque<TraceOrigin>()
    pending.addLast(selected)
    // A recorded root is evidence of membership, even when an intermediate cause was evicted.
    snapshot.filter { it.root == selected }.forEach { pending.addLast(it.origin) }
    while (pending.isNotEmpty()) {
        val origin = pending.removeFirst()
        if (included.add(origin)) {
            byParent[origin].orEmpty().forEach { pending.addLast(it.origin) }
        }
    }

    return included.sortedBy { it.sequence }.map { origin ->
        val event = events.getValue(origin)
        val input = "${origin.label()} ${event.inputKind} ${event.outcome}"
        when (val parent = event.parent) {
            is TraceOrigin -> {
                when {
                    parent !in events -> "gap: missing parent -> $input"
                    event.incomplete -> "${parent.label()} -> $input [incomplete ancestry]"
                    else -> "${parent.label()} -> $input"
                }
            }

            TraceParent.Root -> {
                if (event.incomplete) "gap: unresolved cause -> $input" else input
            }
        }
    }
}

private fun TraceOrigin.label(): String = "${store.value} #$sequence"
