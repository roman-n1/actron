package actron.statechart.test

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExplorationAllocationEvidenceTest {
    private val fixture = CyclicExplorationFixture()
    private val full = ExplorationFrontierMode.Exhaustive
    private val reduced = ExplorationFrontierMode.ExactSnapshotExpansion

    @Test
    fun measureThreadAllocationsWithoutChangingTheDefaultSearch() {
        if (System.getenv("ACTRON_MEASURE_EXPLORATION").orEmpty() != "1") return
        val bean =
            checkNotNull(ManagementFactory.getThreadMXBean() as? ThreadMXBean) {
                "The evidence job requires a JVM with thread allocation monitoring"
            }
        check(bean.isThreadAllocatedMemorySupported)
        bean.isThreadAllocatedMemoryEnabled = true
        val thread = Thread.currentThread().id
        val baseline = fixture.probe(full)
        val candidate = fixture.probe(reduced)
        baseline.result.assertSuccess()
        candidate.result.assertSuccess()
        assertFalse(baseline.result.truncated)
        assertFalse(candidate.result.truncated)
        assertEquals(baseline.result.coverage, candidate.result.coverage)
        assertEquals(baseline.result.scenarios, candidate.result.scenarios)
        assertEquals(31, baseline.result.decisions)
        assertEquals(9, candidate.result.decisions)
        assertEquals(ExplorationFrontierMetrics(16, 0), baseline.frontier)
        assertEquals(ExplorationFrontierMetrics(1, 5), candidate.frontier)

        repeat(3) {
            measure(bean, thread, full, baseline.result.decisions)
            measure(bean, thread, reduced, candidate.result.decisions)
        }
        val baselineBatches = LongArray(7)
        val candidateBatches = LongArray(7)
        for (index in baselineBatches.indices) {
            if (index % 2 == 0) {
                baselineBatches[index] = measure(bean, thread, full, baseline.result.decisions)
                candidateBatches[index] = measure(bean, thread, reduced, candidate.result.decisions)
            } else {
                candidateBatches[index] = measure(bean, thread, reduced, candidate.result.decisions)
                baselineBatches[index] = measure(bean, thread, full, baseline.result.decisions)
            }
        }
        println("actron-allocation-reference: decisions=31; peakPending=16; retainedKeys=0")
        println("actron-allocation-experiment: decisions=9; peakPending=1; retainedKeys=5")
        println("actron-allocated-bytes-per-batch: exhaustive=${baselineBatches.joinToString(",")}; reduced=${candidateBatches.joinToString(",")}")
        println("actron-median-allocated-bytes-per-search: exhaustive=${median(baselineBatches) / BATCH}; reduced=${median(candidateBatches) / BATCH}")
    }

    private fun measure(
        bean: ThreadMXBean,
        thread: Long,
        mode: ExplorationFrontierMode,
        expectedDecisions: Int,
    ): Long {
        val before = bean.getThreadAllocatedBytes(thread)
        var decisions = 0
        repeat(BATCH) { decisions += fixture.probe(mode).result.decisions }
        val after = bean.getThreadAllocatedBytes(thread)
        assertEquals(expectedDecisions * BATCH, decisions)
        assertTrue(before >= 0 && after > before)
        return after - before
    }

    private fun median(batches: LongArray): Long = batches.sorted()[batches.size / 2]

    private companion object {
        const val BATCH = 256
    }
}
