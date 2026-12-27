package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.observability.FailureDescriptor
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exhaustive finite, settled decision model for same-activation lane ownership. This
 * checks ownership at the commit boundary, not the executor's physical scheduling.
 */
class LatestOwnershipReferenceTest {
    private enum class Lane { Search, Other }

    private enum class Registration(
        val lane: Lane,
    ) {
        Latest(Lane.Search),
        Sequential(Lane.Search),
        Unrelated(Lane.Other),
    }

    private data class Owner(
        val command: Int,
        val lane: Lane,
    )

    private data class Model(
        val issued: Int = 0,
        val owners: Set<Owner> = emptySet(),
        val value: Int = 0,
    )

    private sealed interface Operation {
        data class Register(
            val kind: Registration,
        ) : Operation

        data class Result(
            val id: Int,
        ) : Operation

        data class Complete(
            val id: Int,
        ) : Operation

        data class Fail(
            val id: Int,
        ) : Operation

        data class Abandon(
            val id: Int,
        ) : Operation
    }

    private data class Outcome(
        val model: Model,
        val handled: Boolean = true,
    )

    private fun operations(model: Model): List<Operation> =
        buildList {
            if (model.issued < MAX_REGISTRATIONS) {
                addAll(Registration.entries.map { Operation.Register(it) })
            }
            for (id in 1..model.issued) {
                add(Operation.Result(id))
                add(Operation.Complete(id))
                add(Operation.Fail(id))
                add(Operation.Abandon(id))
            }
        }

    private fun next(
        model: Model,
        op: Operation,
    ): Outcome =
        when (op) {
            is Operation.Register -> {
                Outcome(register(model, op.kind))
            }

            is Operation.Result -> {
                if (model.owners.any { it.command == op.id }) Outcome(model.copy(value = op.id)) else Outcome(model, handled = false)
            }

            is Operation.Complete -> {
                finish(model, op.id)
            }

            is Operation.Fail -> {
                finish(model, op.id, -op.id)
            }

            is Operation.Abandon -> {
                finish(model, op.id)
            }
        }

    private fun register(
        model: Model,
        kind: Registration,
    ): Model {
        val id = model.issued + 1
        val surviving = if (kind == Registration.Latest) model.owners.filter { it.lane != Lane.Search }.toSet() else model.owners
        return model.copy(issued = id, owners = surviving + Owner(id, kind.lane))
    }

    private fun finish(
        model: Model,
        id: Int,
        value: Int = model.value,
    ): Outcome {
        val surviving = model.owners.filter { it.command != id }.toSet()
        return if (surviving == model.owners) Outcome(model, handled = false) else Outcome(model.copy(owners = surviving, value = value))
    }

    private sealed interface Act : Action {
        data class Issue(
            val kind: Registration,
        ) : Act

        data class Report(
            val id: Int,
        ) : Act
    }

    private val active = StateId("Active")
    private val search = LaneId("search")
    private val other = LaneId("other")
    private val machine =
        Machine<Int, Act, Unit, Event>(
            DefinitionId("latest-lane-reference"),
            DefinitionVersion("1"),
            StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
        ) {
            onAction(active, ActionMatcher.of<Act.Issue>("issue")) {
                when ((action as Act.Issue).kind) {
                    Registration.Latest -> command(Unit, search, ConcurrencyPolicy.Latest)
                    Registration.Sequential -> command(Unit, search, ConcurrencyPolicy.Sequential)
                    Registration.Unrelated -> command(Unit, other, ConcurrencyPolicy.Sequential)
                }
            }
            onAction(active, ActionMatcher.of<Act.Report>("report")) { context = (action as Act.Report).id }
            onAction(active, ActionMatcher.of<CommandFailure>("failure")) { context = -(action as CommandFailure).command.value.toInt() }
        }

    private fun input(op: Operation): MachineInput<Act> =
        when (op) {
            is Operation.Register -> MachineInput.Dispatch(Act.Issue(op.kind), MachineTime.Zero)
            is Operation.Result -> MachineInput.CommandResult(CommandId(op.id.toLong()), Act.Report(op.id), MachineTime.Zero)
            is Operation.Complete -> MachineInput.CommandCompleted(CommandId(op.id.toLong()), MachineTime.Zero)
            is Operation.Fail -> MachineInput.CommandFailed(CommandId(op.id.toLong()), FailureDescriptor.of(IllegalStateException("test failure")), MachineTime.Zero)
            is Operation.Abandon -> MachineInput.CommandAbandoned(CommandId(op.id.toLong()), AbandonReason.Superseded, MachineTime.Zero)
        }

    private data class Witness(
        val path: List<Operation>,
        val snapshot: MachineSnapshot<Int>,
    )

    private fun compare(
        before: MachineSnapshot<Int>,
        decision: Decision<Int, Unit, Event>,
        expected: Outcome,
        path: List<Operation>,
    ) {
        val canonical = expected.model
        val note = path.toString()
        assertEquals(
            if (expected.handled) DecisionOutcome.Handled else DecisionOutcome.Ignored(IgnoreReason.StaleCommand),
            decision.outcome,
            note,
        )
        if (!expected.handled) assertSame(before, decision.snapshot, note)
        val actual = decision.snapshot
        assertEquals(before.revision + if (expected.handled) 1 else 0, actual.revision, note)
        assertEquals(canonical.value, actual.context, note)
        assertEquals(canonical.issued.toLong(), actual.counters.commands, note)
        assertEquals(before.activations, actual.activations, note)
        val lanes = mapOf(Lane.Search to search, Lane.Other to other)
        assertEquals(canonical.owners.associate { CommandId(it.command.toLong()) to lanes.getValue(it.lane) }, actual.commands.mapValues { it.value.lane }, note)
        assertTrue(actual.commands.values.all { it.scope == before.activations.getValue(active) }, note)
        val expectedStarted = if (path.last() is Operation.Register) listOf(CommandId(canonical.issued.toLong())) else emptyList()
        assertEquals(expectedStarted, decision.commands.map { it.id }, note)
    }

    @Test
    fun everyBoundedLaneOwnershipEdge_matchesTheRealDecision() {
        val initial = Model()
        val snapshot = machine.decide(machine.initialSnapshot(0), MachineInput.Start(MachineTime.Zero)).snapshot
        val witnesses = mutableMapOf(initial to Witness(emptyList(), snapshot))
        val queue = ArrayDeque(listOf(initial))
        var edges = 0
        while (queue.isNotEmpty()) {
            val model = queue.removeFirst()
            val witness = witnesses.getValue(model)
            for (op in operations(model)) {
                val expected = next(model, op)
                val path = witness.path + op
                val decision = machine.decide(witness.snapshot, input(op))
                compare(witness.snapshot, decision, expected, path)
                edges++
                if (expected.model !in witnesses) {
                    witnesses[expected.model] = Witness(path, decision.snapshot)
                    queue.addLast(expected.model)
                }
            }
        }
        assertEquals(689, witnesses.size)
        assertEquals(10_648, edges)
    }

    private companion object {
        const val MAX_REGISTRATIONS = 4
    }
}
