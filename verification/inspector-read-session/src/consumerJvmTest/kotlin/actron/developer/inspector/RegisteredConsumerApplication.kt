package actron.developer.inspector

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

internal const val CONSUMER_FIRST = "switch/first"
internal const val CONSUMER_SECOND = "switch/second"
internal const val CONSUMER_WORK = "work/third"

/** Local owner composition root; the registry observer is appended to the ordinary factory's observers. */
internal class RegisteredConsumerApplication(
    scope: CoroutineScope,
    privateLabel: String,
) {
    private val registry = StructuralInspectorRegistry()
    private val firstReady = CommitReceipt<ConsumerState, ConsumerAction, Unit, Nothing>()
    private val secondReady = CommitReceipt<ConsumerState, ConsumerAction, Unit, Nothing>()
    private val workReady = CommitReceipt<String, ConsumerWorkAction, String, Event>()
    private val workControl = ConsumerWorkControl()
    private val switch = consumerDefinition()
    private val workDefinition = consumerWorkDefinition()

    val first =
        registry.register(CONSUMER_FIRST, switch) { observer ->
            createConsumerSwitchStore(switch, "$privateLabel-FIRST", scope, listOf(observer, firstReady))
        }
    val second =
        registry.register(CONSUMER_SECOND, switch) { observer ->
            createConsumerSwitchStore(switch, "$privateLabel-SECOND", scope, listOf(observer, secondReady))
        }
    val work =
        registry.register(CONSUMER_WORK, workDefinition) { observer ->
            createConsumerWorkStore(workDefinition, workControl, scope, listOf(observer, workReady))
        }

    suspend fun start(): FrozenStructuralSelection {
        first.start()
        second.start()
        work.start()
        firstReady.await(1)
        secondReady.await(1)
        workReady.await(1)
        return registry.freeze(listOf(CONSUMER_FIRST, CONSUMER_SECOND, CONSUMER_WORK))
    }

    suspend fun toggleFirst() = toggle(first, firstReady)

    suspend fun toggleSecond() = toggle(second, secondReady)

    private suspend fun toggle(
        store: ConsumerSwitchStore,
        ready: CommitReceipt<ConsumerState, ConsumerAction, Unit, Nothing>,
    ) {
        val expected = store.state.value.revision + 1
        store.dispatch(ConsumerAction.Toggle)
        ready.await(expected)
    }

    suspend fun startWork() {
        val expected = work.state.value.revision + 1
        work.dispatch(ConsumerWorkAction.Load)
        workReady.await(expected)
        withTimeout(5_000) { workControl.awaitCommandStarted() }
    }

    suspend fun finishWork() {
        workControl.finish()
        val done =
            withTimeout(5_000) {
                work.state.first {
                    it.configuration.active
                        .single()
                        .value == "Done"
                }
            }
        workReady.await(done.revision)
    }

    fun close() {
        registry.close()
        first.close()
        second.close()
        work.close()
    }

    suspend fun closeAndJoin() {
        registry.close()
        first.closeAndJoin()
        second.closeAndJoin()
        work.closeAndJoin()
    }
}

/** Test-owner synchronization only. No state projection, commands, discovery or observation export. */
private class CommitReceipt<C : Any, A : Action, CMD : Any, E : Event> : DecisionObserver<C, A, CMD, E> {
    private val through = MutableStateFlow(0L)

    override fun onCommitted(
        input: InputAttribution,
        machineInput: MachineInput<A>,
        decision: Decision<C, CMD, E>,
    ) {
        through.value = decision.snapshot.revision
    }

    suspend fun await(revision: Long) {
        withTimeout(5_000) { through.first { it >= revision } }
    }
}
