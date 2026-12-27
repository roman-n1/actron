package actron.statechart.machine

import actron.core.Action
import actron.core.ActronStoreDsl
import actron.core.Event
import actron.statechart.StateId
import kotlinx.coroutines.ensureActive

internal data class BehaviorTransition(
    val target: StateId,
) : Action

internal interface TransitionRequestScope {
    fun requestTransition(target: StateId)
}

internal sealed interface ActionDestination {
    data object Stay : ActionDestination

    data class Move(
        val target: StateId,
    ) : ActionDestination
}

/** Immutable entry data and state-owned suspend operations. Blocking I/O still needs its own dispatcher. */
@ActronStoreDsl
internal class BehaviorEntryScope<C : Any, A : Action, CMD : Any, E : Event> internal constructor(
    override val state: C,
    val now: MachineTime,
    private val publish: (EntryOutput<A>) -> Unit,
    private val execute: suspend (CMD) -> Unit,
) : ScreenEntryScope<C, A, E> {
    suspend fun target(state: C) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        publish(EntryOutput.Transition(context = state, expectedContext = this.state))
    }

    /** Applies a result to the current snapshot through a state-owned queued action. */
    override suspend fun dispatch(action: A) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        publish(EntryOutput.Dispatch(action = action))
    }

    suspend fun command(command: CMD) = execute(command)

    override suspend fun event(event: E) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        publish(EntryOutput.Emit(event = event))
    }
}

internal class EntryExecution<C : Any, A : Action, CMD : Any>(
    val context: C,
    val now: MachineTime,
    val publish: (EntryOutput<A>) -> Unit,
    val execute: suspend (CMD) -> Unit,
)

internal data class EntryDestination<C : Any>(
    val context: C,
    val target: StateId,
)
