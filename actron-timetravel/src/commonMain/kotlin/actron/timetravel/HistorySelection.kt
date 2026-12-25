package actron.timetravel

/**
 * Immutable selected frame shared by history renderers. Leaving preview keeps the chosen
 * entry pinned; it does not restore application state or re-execute any recorded work.
 * A new recording/source starts with a new selection.
 */
class HistorySelection<S : Any> private constructor(
    private val frame: HistoryFrameSelection<S>,
) {
    constructor() : this(HistoryFrameSelection.Empty())

    /** Reports the selected frame synchronously, if one has been chosen. */
    fun withSelection(accept: (HistoryEntry<S>) -> Unit) {
        if (frame is HistoryFrameSelection.Picked) accept(frame.entry)
    }

    /** Reports the preview synchronously, only while previewing. */
    fun withPreview(accept: (HistoryEntry<S>) -> Unit) {
        if (frame is HistoryFrameSelection.Picked && frame.previewing) accept(frame.entry)
    }

    fun select(entry: HistoryEntry<S>): HistorySelection<S> = if (frame is HistoryFrameSelection.Picked && frame.previewing && frame.entry === entry) this else HistorySelection(HistoryFrameSelection.Picked(entry, true))

    fun previewSelected(): HistorySelection<S> = if (frame is HistoryFrameSelection.Picked && !frame.previewing) HistorySelection(HistoryFrameSelection.Picked(frame.entry, true)) else this

    fun returnToLive(): HistorySelection<S> = if (frame is HistoryFrameSelection.Picked && frame.previewing) HistorySelection(HistoryFrameSelection.Picked(frame.entry, false)) else this
}

private sealed interface HistoryFrameSelection<S : Any> {
    class Empty<S : Any> : HistoryFrameSelection<S>

    class Picked<S : Any>(
        val entry: HistoryEntry<S>,
        val previewing: Boolean,
    ) : HistoryFrameSelection<S>
}
