@file:OptIn(actron.core.InternalActronApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.InputId
import actron.developer.action.ReceiptFinish
import kotlinx.coroutines.CompletableDeferred

/** One accepted offer; its reservation and completion follow it through cut and core queues. */
internal class MachineStoreSubmission<A : Action>(
    val input: MachineInput<A>,
    var counted: Boolean = false,
    val completion: MachineStoreCompletion = MachineStoreCompletion.Detached,
)

internal sealed interface MachineStoreCompletion {
    fun complete()

    fun fail(error: Throwable)

    fun attributed(input: InputId) {}

    fun decided(outcome: DecisionOutcome) {}

    fun committed(revision: Long) {}

    fun prepareFinish(finish: ReceiptFinish): () -> Unit = ::complete

    data object Detached : MachineStoreCompletion {
        override fun complete() {}

        override fun fail(error: Throwable) {}
    }

    class Awaited(
        val deferred: CompletableDeferred<Unit>,
    ) : MachineStoreCompletion {
        override fun complete() {
            deferred.complete(Unit)
        }

        override fun fail(error: Throwable) {
            deferred.completeExceptionally(error)
        }
    }
}
