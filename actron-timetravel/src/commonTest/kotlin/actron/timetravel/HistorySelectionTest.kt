package actron.timetravel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class HistorySelectionTest {
    @Test
    fun leavingPreviewKeepsSelectedFramePinnedAfterEviction() {
        val history = HistoryTimeline<String>(capacity = 1)
        val machine = history.machine("weather")
        val details = HistoryDetails("select", "test", "accepted", emptyList(), emptyList())
        val at = Instant.parse("2026-01-01T00:00:00Z")
        history.append(machine, 0, details, "Search", at)
        val first = history.entries.value.single()
        val selected = HistorySelection<String>().select(first)
        history.append(machine, 0, details, "Weather", at)
        val second = history.entries.value.single()

        val live = selected.returnToLive()
        assertTrue(buildList { live.withPreview { add(it) } }.isEmpty())
        assertSame(first, buildList { live.withSelection { add(it) } }.single())
        assertEquals("Search", buildList { live.previewSelected().withPreview { add(it) } }.single().snapshot)
        assertSame(second, buildList { live.select(second).withPreview { add(it) } }.single())
        assertSame(first, buildList { selected.withPreview { add(it) } }.single())
    }

    @Test
    fun emptySelectionCannotPreviewAndRepeatedControlsDoNotReplaceState() {
        val empty = HistorySelection<String>()
        assertTrue(buildList { empty.withSelection { add(it) } }.isEmpty())
        assertTrue(buildList { empty.withPreview { add(it) } }.isEmpty())
        assertSame(empty, empty.previewSelected())
        assertSame(empty, empty.returnToLive())
    }
}
