package actron.example.weather.app.debug

import actron.developer.inspector.InspectorMetadataDefinition
import actron.developer.inspector.InspectorMetadataRead
import actron.developer.inspector.OwnerApprovedMetadataGroup
import actron.statechart.machine.MachineStore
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
            val machine = metadataSwitchMachine()
            val first = MetadataSwitchCapture()
            val second = MetadataSwitchCapture()
            val storeA = MachineStore(machine, MetadataSwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(first))
            val storeB = MachineStore(machine, MetadataSwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(second))
            try {
                storeA.start()
                storeB.start()
                runCurrent()
                storeA.dispatch(MetadataSwitchAction.Toggle)
                runCurrent()
                assertEquals(MetadataSwitchState.On, storeA.state.value.context)
                assertEquals(MetadataSwitchState.Off, storeB.state.value.context)
                val approvedA = first.approved(metadataSwitchDefinition(machine, "first"))
                val approvedB = second.approved(metadataSwitchDefinition(machine, "second"))
                OwnerApprovedMetadataGroup(listOf(approvedA, approvedB)).use { group ->
                    assertEquals(listOf("first", "second"), group.discover().map { it.instance })
                    assertEquals(listOf("On"), assertIs<InspectorMetadataRead.Attached>(group.read("first")).frames.last().active)
                    assertEquals(listOf("Off"), assertIs<InspectorMetadataRead.Attached>(group.read("second")).frames.last().active)
                    assertEquals(InspectorMetadataRead.Closed, group.read("not-approved"))
                    // Owner revokes only the first capability; no data from it can be read again.
                    approvedA.close()
                    storeB.dispatch(MetadataSwitchAction.Toggle)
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
        val first = MetadataSwitchCapture()
        val second = MetadataSwitchCapture()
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
        val captures = List(9) { MetadataSwitchCapture() }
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
}
