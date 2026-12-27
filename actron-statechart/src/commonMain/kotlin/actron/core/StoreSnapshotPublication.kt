package actron.core

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * One cell linearizes the committed snapshot and explicit close, without taking the processor's
 * transition mutex. The envelopes use identity equality: no application equality or callback
 * runs inside the atomic comparison. Closing an unread Store must not invoke its saver.
 */
internal class StoreSnapshotPublication<S : State>(
    restore: () -> S,
) {
    private sealed interface Cell<out S : State> {
        val state: S

        // An unread cell has no state value. Only read after initialize has completed.
        sealed interface Unread : Cell<Nothing> {
            override val state: Nothing get() = error("[Actron] The Store snapshot is not restored")
        }

        data object AwaitingRestore : Unread

        data object SealedBeforeRestore : Unread

        sealed interface Resolved<out S : State> : Cell<S>

        class Open<S : State>(
            override val state: S,
        ) : Resolved<S>

        class Sealed<S : State>(
            override val state: S,
        ) : Resolved<S>
    }

    private val cell = MutableStateFlow<Cell<S>>(Cell.AwaitingRestore)

    // Memoize completion, not the restored value: once superseded it must not be retained.
    private val initialize =
        lazy {
            val restored = restore()
            cell.update { previous ->
                when (previous) {
                    Cell.AwaitingRestore -> Cell.Open(restored)
                    Cell.SealedBeforeRestore -> Cell.Sealed(restored)
                    else -> previous
                }
            }
        }

    val current: S get() = resolved().state

    private fun resolved(): Cell<S> {
        initialize.value
        // Once restored, no operation returns the cell to an unread state.
        return cell.value
    }

    // Only the serialized transition owner publishes, so CAS can lose only to seal().
    fun publish(next: S): Boolean {
        val previous = resolved()
        return previous is Cell.Open && cell.compareAndSet(previous, Cell.Open(next))
    }

    fun seal() {
        cell.update { previous ->
            when (previous) {
                Cell.AwaitingRestore -> Cell.SealedBeforeRestore
                is Cell.Open -> Cell.Sealed(previous.state)
                else -> previous
            }
        }
    }

    // Project the same atomic cell for both value and collection. Closing is not an extra
    // snapshot emission; lagging collectors retain StateFlow's equality-based conflation.
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    val state: StateFlow<S> =
        object : StateFlow<S> {
            override val value: S get() = current
            override val replayCache: List<S> get() = listOf(value)

            override suspend fun collect(collector: FlowCollector<S>): Nothing {
                resolved()
                var delivered: Cell<S> = Cell.AwaitingRestore
                return cell.collect(
                    object : FlowCollector<Cell<S>> {
                        override suspend fun emit(value: Cell<S>) {
                            val next = value.state
                            val previous = delivered
                            if (previous is Cell.Resolved && (previous.state === next || previous.state == next)) return
                            delivered = value
                            collector.emit(next)
                        }
                    },
                )
            }
        }
}
