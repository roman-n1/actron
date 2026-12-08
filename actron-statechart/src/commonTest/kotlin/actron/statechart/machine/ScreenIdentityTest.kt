package actron.statechart.machine

import actron.core.Action
import actron.statechart.GuardCheck
import actron.statechart.StateId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
}
