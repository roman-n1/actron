package actron.timetravel.compose

import actron.timetravel.HistoryEntry
import actron.timetravel.HistorySelection
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot

/**
 * Selecting an entry previews its immutable snapshot, including after eviction.
 * A different timeline or recording clears source-local inspection state; reopening the same
 * source preserves it. The first attachment preserves a selection prepared by the host.
 */
@Stable
class HistoryPanelState<S : Any> {
    internal val inspection = HistoryInspection()
    private var source: HistorySourceBinding = HistorySourceBinding.Unbound

    /** First attachment preserves host-preselected entries; a different source starts fresh. */
    internal fun bindSource(next: Any) {
        val previous = source
        if (previous is HistorySourceBinding.Bound && previous.source != next) {
            clearSelection()
            inspection.resetSource()
        }
        source = HistorySourceBinding.Bound(next)
    }

    private var selected by mutableStateOf(HistorySelection<S>())
    var selection: List<HistoryEntry<S>> by mutableStateOf(emptyList())
        private set
    var preview: List<HistoryEntry<S>> by mutableStateOf(emptyList())
        private set

    // Publish both read-only projections together; HistorySelection owns the transition rules.
    private fun publish(next: HistorySelection<S>) {
        if (next === selected) return
        Snapshot.withMutableSnapshot {
            selected = next
            selection = buildList { next.withSelection { add(it) } }
            preview = buildList { next.withPreview { add(it) } }
        }
    }

    // A navigation request is separate from the selected snapshot: clicking an already
    // visible row must not make the layout align it with the top of the viewport.
    internal var scrollRequest: Long by mutableLongStateOf(0L)
        private set

    fun select(entry: HistoryEntry<S>) {
        selectInList(entry)
        scrollRequest++
    }

    internal fun selectInList(entry: HistoryEntry<S>) {
        selection.filter { it.id != entry.id }.forEach { inspection.depart(it.id) }
        publish(selected.select(entry))
    }

    internal fun clearSelection() {
        publish(HistorySelection())
        inspection.clearNavigation()
        scrollRequest++
    }

    internal fun navigate(
        entries: List<HistoryEntry<S>>,
        backward: Boolean,
    ) {
        inspection.retain(entries.map { it.id }.toSet())
        val history = if (backward) inspection.back else inspection.forward
        if (history.isEmpty()) return
        val destination = history.last()
        val current = selection.map { inspection.location(it.id) }
        if (backward) {
            inspection.back = history.dropLast(1)
            inspection.forward = (inspection.forward + current).takeLast(50)
        } else {
            inspection.forward = history.dropLast(1)
            inspection.back = (inspection.back + current).takeLast(50)
        }
        inspection.restore(destination)
        entries.filter { it.id == destination.id }.forEach {
            publish(selected.select(it))
            scrollRequest++
        }
    }

    fun previewSelected() {
        publish(selected.previewSelected())
    }

    fun returnToLive() {
        publish(selected.returnToLive())
    }
}

private sealed interface HistorySourceBinding {
    data object Unbound : HistorySourceBinding

    data class Bound(
        val source: Any,
    ) : HistorySourceBinding
}
