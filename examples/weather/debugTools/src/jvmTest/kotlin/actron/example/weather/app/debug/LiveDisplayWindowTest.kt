package actron.example.weather.app.debug

import actron.developer.inspector.InspectorMetadataDefinition
import actron.developer.inspector.InspectorMetadataFrame
import actron.developer.inspector.InspectorMetadataPoll
import actron.developer.inspector.InspectorMetadataRead
import actron.developer.inspector.LiveDisplayWindow
import actron.developer.inspector.OwnerApprovedMetadataAttachment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class LiveDisplayWindowTest {
    @Test
    fun boundedHostViewKeepsExactLongIdentitiesAndDistinguishesDrainedFromObserved() {
        val window = LiveDisplayWindow(definition(), capacity = 2)
        val high = 9_007_199_254_740_992L
        window.observe(frame(high - 1))
        window.drained(high - 1)
        window.observe(frame(high))
        window.observe(frame(high + 1))
        val snapshot = window.view()
        assertEquals(high + 1, snapshot.knownThrough)
        assertEquals(high - 1, snapshot.drainedThrough)
        assertEquals(listOf(high, high + 1), snapshot.frames.map { it.ordinal })
        assertFailsWith<IllegalArgumentException> { window.observe(frame(high)) }
        assertFailsWith<IllegalArgumentException> { window.drained(high) }
        window.drained(Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, window.view().knownThrough)
    }

    @Test
    fun boundedReadUsesOwnerVocabularyAndTerminallyDropsFramesOnInvalidOrClosedFeed() {
        val nodes = mutableListOf("Working")
        val feed =
            ArrayDeque(
                listOf(
                    InspectorMetadataPoll.Ready(InspectorMetadataFrame(1, nodes, listOf(0))),
                    InspectorMetadataPoll.Drained(2),
                    InspectorMetadataPoll.Ready(InspectorMetadataFrame(3, listOf("Forbidden-raw-user-value"), listOf(0))),
                ),
            )
        var released = 0
        OwnerApprovedMetadataAttachment(definition(), poll = { feed.removeFirst() }, release = { released++ }).use { read ->
            val initial = assertIs<InspectorMetadataRead.Attached>(read.read())
            nodes.clear()
            assertEquals(listOf("Working"), initial.frames.single().active)
            assertEquals(2L, initial.drainedThrough)
            assertEquals(InspectorMetadataRead.Closed, read.read())
            assertEquals(InspectorMetadataRead.Closed, read.read())
        }
        assertEquals(1, released)
    }

    private fun definition() = InspectorMetadataDefinition("owner-instance", "owner-machine", "1", setOf("Working"), 1)

    private fun frame(ordinal: Long) = InspectorMetadataFrame(ordinal, listOf("Working"), listOf(0))
}
