package actron.developer.inspector

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class LocalInspectorConsumerTest {
    @Test
    fun freshConsentDoesNotReleasePreConsentOrRevokedHistory() =
        runBlocking {
            val machine = consumerDefinition()
            val consumer = ConsumerMachine(machine, "switch/first", "PRIVATE-CONSUMER-TEST", this)
            try {
                consumer.start()
                consumer.toggle()
                assertEquals("PRIVATE-CONSUMER-TEST", consumer.store.state.value.context.privateLabel)
                assertFalse(MetadataGroupWire.snapshot(MetadataGroupSlot.Pending).toString().contains("switch/first"))
                consumer.grant().use { attachment ->
                    OwnerApprovedMetadataGroup(listOf(attachment)).use { group ->
                        assertEquals(listOf("On"), attached(attachment).frames.single().active)
                        consumer.toggle()
                        consumer.toggle()
                        consumer.toggle()
                        val retained = attached(attachment)
                        assertEquals(listOf(1L, 4L), retained.frames.map { it.ordinal })
                        assertEquals(listOf("Off"), retained.frames.last().active)
                        val wire = MetadataGroupWire.snapshot(MetadataGroupSlot.Attached(group)).toString()
                        assertFalse(wire.contains("PRIVATE-CONSUMER-TEST"))
                        attachment.close()
                        consumer.toggle()
                        assertEquals(emptyList(), group.discover())
                        assertEquals(InspectorMetadataRead.Closed, attachment.read())
                    }
                }
                consumer.grant().use { fresh ->
                    val entry = attached(fresh)
                    assertEquals(1L, entry.knownThrough)
                    assertEquals(listOf("On"), entry.frames.single().active)
                }
            } finally {
                consumer.store.closeAndJoin()
            }
        }

    private fun attached(attachment: OwnerApprovedMetadataAttachment): InspectorMetadataRead.Attached = assertIs(attachment.read())
}
