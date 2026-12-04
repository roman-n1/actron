package consumer

import actron.compose.rememberViewStore
import actron.core.Action
import actron.core.Event
import actron.decompose.retainedMachine
import actron.logging.Logger
import actron.logging.LoggerJournalSink
import actron.logging.simpleLogging
import actron.observability.StoreInstanceId
import actron.statechart.compose.CollectPendingEffects
import actron.statechart.machine.*
import actron.timetravel.MachinePersistence
import androidx.compose.runtime.Composable
import com.arkivanov.decompose.ComponentContext
import kotlinx.coroutines.CoroutineScope

fun <C : Any, A : Action, CMD : Any, E : Event> restorePublishedCheckpoint(
    persistence: MachinePersistence<C, A, CMD, E>,
    checkpoint: ExecutorCheckpoint<C, CMD>,
): ExecutorCheckpoint<C, CMD> = persistence.restore(persistence.save(checkpoint))

data class Counter(
    val count: Int = 0,
)

data object Increment : Action

data object Ev : Event

data object SampleCommand

val machine =
    typedStateMachine<Counter, Increment, SampleCommand, Ev>(
        DefinitionId("published-counter"),
        DefinitionVersion("1"),
        Counter(),
    ) {
        state<Counter> {
            on<Increment> { target { state.copy(count = state.count + 1) } }
            onEnter { if (state.count > 0) event(Ev) }
        }
    }

fun journalOutput(logger: Logger) = LoggerJournalSink(logger = logger)

fun connectedCounters(scope: CoroutineScope): Pair<MachineStore<Counter, Increment, SampleCommand, Ev>, MachineStore<Counter, Increment, SampleCommand, Ev>> {
    val group = MachineGroup()
    val sender = group.member<Counter, Increment, SampleCommand, Ev>(StoreInstanceId("sender"))
    val receiver = group.member<Counter, Increment, SampleCommand, Ev>(StoreInstanceId("receiver"))
    val sourceStore =
        MachineStore(
            machine,
            Counter(),
            CommandHandler { _, _ -> },
            scope,
            coroutineContext = scope.coroutineContext,
            observers = listOf(sender),
        ) {
            plugin(simpleLogging(logger = Logger { _, _, _ -> }))
        }
    val receivingStore =
        MachineStore(
            machine,
            Counter(),
            CommandHandler { _, _ -> },
            scope,
            coroutineContext = scope.coroutineContext,
            observers = listOf(receiver),
            pendingEffectsConfig = PendingEffectsConfig(policy = { EffectPolicy.Retained() }),
        )
    sender.attach(sourceStore)
    receiver.attach(receivingStore)
    group.route(sender, receiver) { _, carry -> carry(Increment) }
    return sourceStore to receivingStore
}

@Composable
fun CounterUi(store: MachineStore<Counter, Increment, SampleCommand, Ev>): Int = rememberViewStore(store).select { it.context.count }

@Composable
fun MachineUi(store: MachineStore<Counter, Increment, SampleCommand, Ev>) {
    CollectPendingEffects(store.pendingEffects) { it.acknowledge() }
}

fun <C : Any, A : Action, CMD : Any, E : Event> ComponentContext.installPublishedMachine(
    key: String,
    machine: Machine<C, A, CMD, E>,
    initial: C,
    handler: CommandHandler<CMD, A>,
) = retainedMachine(key, machine, initial, handler)
