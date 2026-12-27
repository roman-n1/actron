package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LatestCommandOwnershipTest {
    private sealed interface Act : Action {
        data class Load(
            val query: String,
        ) : Act

        data class Found(
            val text: String,
        ) : Act

        data object Queue : Act

        data object Batch : Act
    }

    private data class Request(
        val query: String,
    )

    private val active = StateId("Active")
    private val lane = LaneId("search")
    private val machine =
        Machine<String, Act, Request, Event>(
            DefinitionId("latest-ownership"),
            DefinitionVersion("1"),
            StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
        ) {
            onAction(active, ActionMatcher.of<Act.Load>("load")) {
                command(Request((action as Act.Load).query), lane, ConcurrencyPolicy.Latest)
            }
            onAction(active, ActionMatcher.of<Act.Found>("found")) {
                context = (action as Act.Found).text
            }
            onAction(active, ActionMatcher.of<Act.Queue>("queue")) {
                command(Request("queued"), lane, ConcurrencyPolicy.Sequential)
                command(Request("unrelated"), LaneId("other"), ConcurrencyPolicy.Sequential)
            }
            onAction(active, ActionMatcher.of<Act.Batch>("batch")) {
                command(Request("never runs"), lane, ConcurrencyPolicy.Latest)
                command(Request("last"), lane, ConcurrencyPolicy.Latest)
            }
        }

    @Test
    fun pureDecisionRevokesOldLaneWithoutDiscardingUnrelatedOrSequentialOwners() {
        val start = machine.decide(machine.initialSnapshot("initial"), MachineInput.Start(MachineTime.Zero)).snapshot
        val old = machine.decide(start, MachineInput.Dispatch(Act.Load("old"), MachineTime.Zero)).snapshot
        val queued = machine.decide(old, MachineInput.Dispatch(Act.Queue, MachineTime.Zero)).snapshot
        assertEquals(setOf(CommandId(1), CommandId(2), CommandId(3)), queued.commands.keys)

        val batch = machine.decide(queued, MachineInput.Dispatch(Act.Batch, MachineTime.Zero))
        assertEquals(listOf(CommandId(5)), batch.commands.map { it.id })
        assertEquals(setOf(CommandId(3), CommandId(5)), batch.snapshot.commands.keys)
        assertEquals(queued.activations, batch.snapshot.activations)
        assertEquals(5L, batch.snapshot.counters.commands)

        for (oldId in listOf(CommandId(1), CommandId(2), CommandId(4))) {
            val result = machine.decide(batch.snapshot, MachineInput.CommandResult(oldId, Act.Found("obsolete"), MachineTime.Zero))
            assertEquals(DecisionOutcome.Ignored(IgnoreReason.StaleCommand), result.outcome)
            assertSame(batch.snapshot, result.snapshot)
        }
        val abandoned = machine.decide(batch.snapshot, MachineInput.CommandAbandoned(CommandId(1), AbandonReason.Superseded, MachineTime.Zero))
        assertEquals(DecisionOutcome.Ignored(IgnoreReason.StaleCommand), abandoned.outcome)
        assertSame(batch.snapshot, abandoned.snapshot)
        val current = machine.decide(batch.snapshot, MachineInput.CommandResult(CommandId(5), Act.Found("fresh"), MachineTime.Zero))
        assertEquals("fresh", current.snapshot.context)
        val unrelated = machine.decide(current.snapshot, MachineInput.CommandResult(CommandId(3), Act.Found("other"), MachineTime.Zero))
        assertEquals("other", unrelated.snapshot.context)
    }

    @Test
    fun newerCommittedRegistrationCannotAcceptThePreviousOwnerResult() =
        runTest {
            val sinks = mutableMapOf<String, ResultSink<Act>>()
            val committed = mutableListOf<String>()
            val observer =
                object : DecisionObserver<String, Act, Request, Event> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<Act>,
                        decision: Decision<String, Request, Event>,
                    ) {
                        committed += decision.snapshot.context
                        // New request registration is already committed, before the executor
                        // has necessarily processed the asynchronous lane cancellation.
                        if (decision.commands.any { it.command == Request("new") }) {
                            sinks.getValue("old").result(Act.Found("obsolete"))
                        }
                    }
                }
            val store =
                MachineStore(
                    machine,
                    "initial",
                    CommandHandler<Request, Act> { command, results ->
                        sinks[command.command.query] = results
                        awaitCancellation()
                    },
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = StandardTestDispatcher(testScheduler),
                    observers = listOf(observer),
                )
            try {
                store.start()
                runCurrent()
                store.dispatch(Act.Load("old"))
                runCurrent()
                assertTrue("old" in sinks)
                store.dispatch(Act.Load("new"))
                runCurrent()
                assertTrue("new" in sinks)
                assertEquals("initial", store.currentState.context)
                assertTrue("obsolete" !in committed, "the older owner must never publish an intermediate commit")
                sinks.getValue("new").result(Act.Found("fresh"))
                runCurrent()
                assertEquals("fresh", store.currentState.context)
            } finally {
                store.closeAndJoin()
            }
        }
}
