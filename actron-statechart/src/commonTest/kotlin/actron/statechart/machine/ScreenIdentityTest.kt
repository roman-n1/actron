package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.statechart.GuardCheck
import actron.statechart.StateId
import actron.statechart.Trigger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class ScreenIdentityTest {
    private sealed interface Phase {
        data class Loading(
            val revision: Int = 1,
        ) : Phase

        data object Ready : Phase

        data object RenamedReady : Phase
    }

    private data class Loaded(
        val revision: Int,
    ) : Action

    private enum class Output : Event {
        Local,
        Global,
    }

    private fun machine() =
        screenMachine<Phase, Loaded, Nothing>(DefinitionId("search"), DefinitionVersion("1"), Phase.Loading()) {
            state<Phase.Loading>(id = StateId("loading")) {
                on<Loaded> {
                    guard("revision-matches", "Result belongs to an older request") { it.revision == state.revision }
                    target { Phase.Ready }
                }
            }
            state<Phase.Ready>(id = StateId("ready"))
        }

    @Test
    fun explicitIdsResolveForwardAndNamedGuardExplainsRejection() {
        val machine = machine()
        val start = machine.decide(machine.initialSnapshot(Phase.Loading()), MachineInput.Start(MachineTime.Zero)).snapshot
        val bad = MachineInput.Dispatch(Loaded(0), MachineTime.Zero)
        val blocked = machine.decideExplained(start, bad)
        assertEquals(start, blocked.decision.snapshot)
        assertEquals(
            "revision-matches",
            blocked.explanation.guards
                .single()
                .label,
        )
        assertEquals(
            GuardCheck.Rejected,
            blocked.explanation.guards
                .single()
                .result,
        )
        val rejection = assertIs<ActionExplanation.Rejected>(machine.explainWhyRejected(blocked)).rejection
        assertEquals("Result belongs to an older request", rejection.guards.single().reason)

        val ready = machine.decide(start, MachineInput.Dispatch(Loaded(1), MachineTime.Zero)).snapshot
        assertEquals(StateId("loading"), machine.chart.initial)
        assertEquals(
            StateId("ready"),
            machine.chart.transitions
                .single()
                .target,
        )
        assertTrue(ready.isActive(StateId("ready")))
        assertEquals(Phase.Ready, ready.context)
    }

    @Test
    fun renamedStateKeepsThePersistedNodeIdentity() {
        val old = machine()
        val loaded = MachineInput.Dispatch(Loaded(1), MachineTime.Zero)
        val oldStart = old.decide(old.initialSnapshot(Phase.Loading()), MachineInput.Start(MachineTime.Zero)).snapshot
        val oldReady = old.decide(oldStart, loaded).snapshot
        val renamed =
            screenMachine<Phase, Loaded, Nothing>(DefinitionId("search"), DefinitionVersion("1"), Phase.Loading()) {
                state<Phase.Loading>(id = StateId("loading")) {
                    on<Loaded> { target { Phase.RenamedReady } }
                }
                state<Phase.RenamedReady>(id = StateId("ready")) {
                    on<Loaded> { reenter() }
                }
            }
        // Simulate the application's context decoder returning the renamed type.
        val restored = renamed.decide(oldReady.copy(context = Phase.RenamedReady), loaded)
        assertEquals(DecisionOutcome.Handled, restored.outcome)
        assertTrue(restored.snapshot.isActive(StateId("ready")))
        assertEquals(Phase.RenamedReady, restored.snapshot.context)
        assertEquals(
            StateId("ready"),
            renamed.chart.transitions
                .first()
                .target,
        )
    }

    @Test
    fun duplicateNamedGuardsAreRejectedRatherThanSharingAPredicate() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                screenMachine<Phase, Loaded, Nothing>(DefinitionId("guards"), DefinitionVersion("1"), Phase.Loading()) {
                    state<Phase.Loading> {
                        on<Loaded> {
                            guard("revision") { false }
                            target { Phase.Ready }
                        }
                        on<Loaded> {
                            guard("revision") { true }
                            reenter()
                        }
                    }
                    state<Phase.Ready>()
                }
            }
        assertTrue(failure.message.orEmpty().contains("Guard 'revision' is implemented twice"))
    }

    @Test
    fun explicitIdMustNotCollideWithTheInferredIdOfAnotherState() {
        assertFailsWith<IllegalArgumentException> {
            screenMachine<Phase, Loaded, Nothing>(DefinitionId("duplicate"), DefinitionVersion("1"), Phase.Loading()) {
                state<Phase.Loading>(id = StateId("Ready"))
                state<Phase.Ready>()
            }
        }
    }

    @Test
    fun stateAndRuleBodiesReadConstructionArgumentsAtTheirDeclaration() {
        var delay = 100.milliseconds
        val order = mutableListOf<String>()
        val screen =
            screenMachine<Phase, Loaded, Nothing>(DefinitionId("timing"), DefinitionVersion("1"), Phase.Loading()) {
                state<Phase.Loading> {
                    order += "state"
                    after(delay) {
                        order += "timer"
                        reenter()
                    }
                }
                delay = 200.milliseconds
                order += "outer"
            }

        assertEquals(
            100.milliseconds,
            assertIs<Trigger.After>(
                screen.chart.transitions
                    .single()
                    .trigger,
            ).delay,
        )
        assertEquals(listOf("state", "timer", "outer"), order)
    }

    @Test
    fun mixedIdsLinkForwardAndBackwardEdgesInDeclarationOrder() {
        fun build(loadingId: StateId) =
            screenMachine<Phase, Loaded, Nothing>(DefinitionId("cycle"), DefinitionVersion("1"), Phase.Loading()) {
                state<Phase.Loading>(id = loadingId) {
                    on<Loaded> {
                        guard { it.revision > 0 }
                        target { Phase.Ready }
                    }
                    on<Loaded> { reenter() }
                }
                state<Phase.Ready> {
                    on<Loaded> { target { Phase.Loading(it.revision) } }
                }
            }

        val loadingA = StateId("loading-a")
        val loadingB = StateId("loading-b")
        val ready = StateId("Ready")
        val first = build(loadingA)
        val second = build(loadingB)
        assertEquals(listOf(loadingA to ready, loadingA to loadingA, ready to loadingA), first.chart.transitions.map { it.source to it.target })
        assertEquals(listOf(loadingB to ready, loadingB to loadingB, ready to loadingB), second.chart.transitions.map { it.source to it.target })

        val start = first.decide(first.initialSnapshot(Phase.Loading()), MachineInput.Start(MachineTime.Zero)).snapshot
        val loaded = MachineInput.Dispatch(Loaded(7), MachineTime.Zero)
        val next = first.decide(start, loaded).snapshot
        assertEquals(Phase.Ready, next.context)
        assertEquals(Phase.Loading(7), first.decide(next, loaded).snapshot.context)
    }

    @Test
    fun localOutputsStillTakePriorityOverMachineWideOutputs() {
        fun build(initial: Phase) =
            screenMachine<Phase, Loaded, Output>(DefinitionId("output-order"), DefinitionVersion("1"), initial) {
                onEvent<Loaded> { _, _ -> Output.Global }
                state<Phase.Loading>(id = StateId("loading")) {
                    onEvent<Loaded> { _, _ -> Output.Local }
                }
                state<Phase.Ready>()
            }

        fun output(initial: Phase): Output {
            val screen = build(initial)
            val start = screen.decide(screen.initialSnapshot(initial), MachineInput.Start(MachineTime.Zero)).snapshot
            return screen
                .decide(start, MachineInput.Dispatch(Loaded(1), MachineTime.Zero))
                .effects
                .single()
                .event
        }

        assertEquals(Output.Local, output(Phase.Loading()))
        assertEquals(Output.Global, output(Phase.Ready))
    }

    @Test
    fun anUndeclaredTargetStillFailsBeforeTheMachineCanStart() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                screenMachine<Phase, Loaded, Nothing>(DefinitionId("missing-target"), DefinitionVersion("1"), Phase.Loading()) {
                    state<Phase.Loading>(id = StateId("loading")) {
                        on<Loaded> { target { Phase.Ready } }
                    }
                }
            }
        assertTrue(failure.message.orEmpty().contains("Every referenced state type must be declared"))
    }

    @Test
    fun duplicateStateAndDuplicateExplicitIdentityAreRejected() {
        for (declare in listOf<ScreenMachineBuilder<Phase, Loaded, Nothing>.() -> Unit>(
            {
                state<Phase.Loading>()
                state<Phase.Loading>()
            },
            {
                state<Phase.Loading>(id = StateId("same"))
                state<Phase.Ready>(id = StateId("same"))
            },
        )) {
            assertFailsWith<IllegalArgumentException> {
                screenMachine(DefinitionId("duplicate"), DefinitionVersion("1"), Phase.Loading(), declare)
            }
        }
    }
}
