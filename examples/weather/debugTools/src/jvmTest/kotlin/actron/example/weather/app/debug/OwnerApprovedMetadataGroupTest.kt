package actron.example.weather.app.debug

import actron.core.Action
import actron.core.InputAttribution
import actron.statechart.StateId
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.statechart.machine.screenMachine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class OwnerApprovedMetadataGroupTest {
    @Test
    fun twoActualStoresOfOneNonWeatherDefinitionRemainIndependent() =
        runTest {
            val machine =
                screenMachine<SwitchState, SwitchAction, Nothing>(
                    DefinitionId("switch"),
                    DefinitionVersion("1"),
                    SwitchState.Off,
                ) {
                    state<SwitchState.Off>(StateId("Off")) {
                        on<SwitchAction.Toggle> { target { SwitchState.On } }
                    }
                    state<SwitchState.On>(StateId("On")) {
                        on<SwitchAction.Toggle> { target { SwitchState.Off } }
                    }
                }

            fun definition(instance: String) =
                InspectorMetadataDefinition(
                    instance,
                    machine.id.value,
                    machine.version.value,
                    machine.chart.states
                        .map { it.id.value }
                        .toSet(),
                    machine.chart.transitions.size,
                )
            val first = Capture()
            val second = Capture()
            val storeA = MachineStore(machine, SwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(first))
            val storeB = MachineStore(machine, SwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(second))
            try {
                storeA.start()
                storeB.start()
                runCurrent()
                storeA.dispatch(SwitchAction.Toggle)
                runCurrent()
                assertEquals(SwitchState.On, storeA.state.value.context)
                assertEquals(SwitchState.Off, storeB.state.value.context)
                val approvedA = first.approved(definition("first"))
                val approvedB = second.approved(definition("second"))
                OwnerApprovedMetadataGroup(listOf(approvedA, approvedB)).use { group ->
                    assertEquals(listOf("first", "second"), group.discover().map { it.instance })
                    assertEquals(listOf("On"), assertIs<InspectorMetadataRead.Attached>(group.read("first")).frames.last().active)
                    assertEquals(listOf("Off"), assertIs<InspectorMetadataRead.Attached>(group.read("second")).frames.last().active)
                    assertEquals(InspectorMetadataRead.Closed, group.read("not-approved"))
                    // Owner revokes only the first capability; no data from it can be read again.
                    approvedA.close()
                    storeB.dispatch(SwitchAction.Toggle)
                    runCurrent()
                    assertEquals(listOf("second"), group.discover().map { it.instance })
                    assertEquals(InspectorMetadataRead.Closed, group.read("first"))
                    assertEquals(listOf("On"), assertIs<InspectorMetadataRead.Attached>(group.read("second")).frames.last().active)
                }
                assertEquals(1, first.released)
                assertEquals(1, second.released)
            } finally {
                storeA.close()
                storeB.close()
            }
        }

    @Test
    fun rejectsDuplicateIdentityWithoutTakingOwnership() {
        val first = Capture()
        val second = Capture()
        val definition = InspectorMetadataDefinition("same", "switch", "1", setOf("Off"), 1)
        first.approved(definition).use { a ->
            second.approved(definition).use { b ->
                assertFailsWith<IllegalArgumentException> { OwnerApprovedMetadataGroup(listOf(a, b)) }
                assertEquals(0, first.released)
                assertEquals(0, second.released)
            }
        }
        assertEquals(1, first.released)
        assertEquals(1, second.released)
    }

    @Test
    fun rejectsOversizeGroupWithoutTakingOwnership() {
        val captures = List(9) { Capture() }
        val attachments =
            captures.mapIndexed { index, capture ->
                capture.approved(InspectorMetadataDefinition("instance-$index", "switch", "1", setOf("Off"), 1))
            }
        try {
            assertFailsWith<IllegalArgumentException> { OwnerApprovedMetadataGroup(attachments) }
            assertEquals(List(9) { 0 }, captures.map { it.released })
        } finally {
            attachments.forEach { it.close() }
        }
        assertEquals(List(9) { 1 }, captures.map { it.released })
    }

    private sealed interface SwitchState {
        data object Off : SwitchState

        data object On : SwitchState
    }

    private sealed interface SwitchAction : Action {
        data object Toggle : SwitchAction
    }

    /** Test dispatcher only: capture the real committed projection, not a simulator of the Store. */
    private class Capture : DecisionObserver<SwitchState, SwitchAction, Unit, Nothing> {
        private var ordinal = 0L
        private var pending: InspectorMetadataPoll = InspectorMetadataPoll.Drained(0)
        var released = 0
            private set

        override fun onCommitted(
            input: InputAttribution,
            machineInput: MachineInput<SwitchAction>,
            decision: Decision<SwitchState, Unit, Nothing>,
        ) {
            ordinal++
            pending =
                InspectorMetadataPoll.Ready(
                    InspectorMetadataFrame(
                        ordinal,
                        decision.snapshot.configuration.active
                            .map { it.value },
                        decision.transitions
                            .map { it.index }
                            .distinct()
                            .sorted(),
                    ),
                )
        }

        fun approved(definition: InspectorMetadataDefinition) =
            OwnerApprovedMetadataAttachment(
                definition,
                poll = {
                    val current = pending
                    pending = InspectorMetadataPoll.Drained(ordinal)
                    current
                },
                release = { released++ },
            )
    }
}
