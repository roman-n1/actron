package actron.statechart.machine

import actron.core.Action
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Direct tests of the queue's ownership boundary, independent of scheduler shutdown. */
class MachineStoreQueueCancellationTest {
    private data class Offer(
        val value: Int,
    ) : Action

    private class Fixture {
        val owner = Job()
        val work = MachineStoreWork<Offer>(AdmissionPolicy.Unbounded)
        val handed = mutableListOf<MachineInput<Offer>>()

        fun queue(onHandOff: () -> Unit = {}): MachineStoreQueue<Offer> =
            MachineStoreQueue(MachineStoreGate(), work, owner) {
                handed += it.input
                onHandOff()
            }

        fun input(value: Int): MachineInput<Offer> = MachineInput.Dispatch(Offer(value), MachineTime.Zero)

        fun submission(
            value: Int,
            receipt: CompletableDeferred<Unit> = CompletableDeferred(),
        ): MachineStoreSubmission<Offer> = MachineStoreSubmission(input(value), completion = MachineStoreCompletion.Awaited(receipt))
    }

    @Test
    fun emptyDrainLeavesTheQueueReadyForTheNextOffer() {
        val f = Fixture()
        val queue = f.queue()
        queue.drain()
        assertEquals(0, queue.pendingHandoffs)
        assertTrue(f.handed.isEmpty())
        assertEquals(Admission.Accepted, queue.submit(f.submission(1)))
        queue.drain()
        queue.handoffFinished()
        assertEquals(listOf(f.input(1)), f.handed)
        assertEquals(0, queue.pendingHandoffs)
        assertTrue(queue.close())
        assertFalse(queue.close(), "cleanup is owned by exactly one close")
        f.owner.cancel()
    }

    @Test
    fun reentrantOfferWaitsForTheElectedDrainer() {
        val f = Fixture()
        var reenter: () -> Unit = { error("queue is not ready") }
        val queue =
            f.queue {
                if (f.handed.size == 1) reenter()
            }
        reenter = {
            queue.enqueue(f.input(2))
            assertEquals(listOf(f.input(1)), f.handed, "the second handoff cannot nest inside the first")
        }
        assertEquals(Admission.Accepted, queue.submit(f.submission(1)))
        queue.drain()
        queue.handoffFinished()
        queue.handoffFinished()
        assertEquals(listOf(f.input(1), f.input(2)), f.handed)
        assertEquals(0, queue.pendingHandoffs)
        assertTrue(queue.close())
        f.owner.cancel()
    }

    @Test
    fun cancellationBeforeDrainKeepsAcceptedReceiptForClose() {
        val f = Fixture()
        val queue = f.queue()
        val receipt = CompletableDeferred<Unit>()
        assertEquals(Admission.Accepted, queue.submit(f.submission(1, receipt)))
        f.owner.cancel()
        queue.drain()
        assertTrue(f.handed.isEmpty())
        assertEquals(1, queue.pendingHandoffs)
        assertFalse(receipt.isCompleted)
        assertTrue(queue.close())
        assertTrue(receipt.isCompleted)
        assertEquals(0, queue.pendingHandoffs)
        assertEquals(0, f.work.pendingAdmissions)
        assertFalse(queue.close())
    }

    @Test
    fun ownerCancellationDuringHandoffLeavesLaterOfferForClose() {
        val f = Fixture()
        val queue = f.queue { f.owner.cancel() }
        val later = CompletableDeferred<Unit>()
        assertEquals(Admission.Accepted, queue.submit(f.submission(1)))
        assertEquals(Admission.Accepted, queue.submit(f.submission(2, later)))
        queue.drain()
        queue.handoffFinished()
        assertEquals(listOf(f.input(1)), f.handed)
        assertEquals(1, queue.pendingHandoffs)
        assertFalse(later.isCompleted)
        assertTrue(queue.close())
        assertTrue(later.isCompleted)
        assertEquals(0, queue.pendingHandoffs)
        assertEquals(0, f.work.pendingAdmissions)
    }

    @Test
    fun thawAfterOwnerEndsDoesNotTransferTheCapturedCut() {
        val f = Fixture()
        val queue = f.queue()
        queue.freeze()
        val receipt = CompletableDeferred<Unit>()
        assertEquals(Admission.Accepted, queue.submit(f.submission(1, receipt)))
        f.owner.cancel()
        queue.thaw()
        assertEquals(1, queue.heldInputs, "terminal cut inputs stay held until close releases them")
        assertEquals(0, queue.pendingHandoffs)
        assertTrue(f.handed.isEmpty())
        assertFalse(receipt.isCompleted)
        assertTrue(queue.close())
        assertTrue(receipt.isCompleted)
        assertEquals(0, queue.heldInputs)
        assertEquals(0, f.work.pendingAdmissions)
    }
}
