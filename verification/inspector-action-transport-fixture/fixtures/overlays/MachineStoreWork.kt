@file:OptIn(actron.core.InternalActronApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.DiscardReason
import actron.core.InputAttribution
import actron.core.InputId
import actron.core.InputKind
import actron.core.StoreTrace
import actron.developer.action.ReceiptDiscard
import actron.developer.action.ReceiptFinish
import actron.developer.action.receiptProcessing
import kotlin.concurrent.Volatile

/**
 * Owns admission reservations and the association with core input IDs. Queue operations may
 * acquire tracking while holding the cut gate; traces never acquire the cut gate while here.
 */
internal class MachineStoreWork<A : Action>(
    private val admission: AdmissionPolicy,
) {
    private val tracking = MachineStoreGate()
    private var waiting = 0
    private val submitted = mutableMapOf<InputId, MachineStoreSubmission<A>>()

    private sealed interface Registration<A : Action> {
        class Idle<A : Action> : Registration<A>

        class Handoff<A : Action>(
            val submission: MachineStoreSubmission<A>,
        ) : Registration<A>
    }

    private var registration: Registration<A> = Registration.Idle()

    // Ordinary stores never take the extra decision-evidence lock. Only an explicit
    // receipt-bearing handoff enables it; the flag is monotonic for this Store.
    @Volatile
    private var receiptsEnabled = false

    val pendingAdmissions: Int get() = tracking.locked { waiting }

    fun reserve(submission: MachineStoreSubmission<A>): Admission =
        tracking.locked {
            val policy = admission
            if (policy is AdmissionPolicy.Bounded && waiting >= policy.maxPending) {
                Admission.Rejected(waiting, policy.maxPending)
            } else {
                waiting++
                submission.counted = true
                Admission.Accepted
            }
        }

    fun track(trace: StoreTrace<MachineSnapshot<*>, MachineInput<A>, *>) {
        val completions =
            tracking.locked {
                when (trace) {
                    is StoreTrace.InputAccepted -> {
                        accepted(trace.input, trace.kind)
                        emptyList()
                    }

                    is StoreTrace.ProcessingStarted -> {
                        submitted[trace.input]?.let(::releaseReservation)
                        emptyList()
                    }

                    is StoreTrace.StateCommitted -> {
                        if (receiptsEnabled) submitted[trace.input]?.completion?.committed(trace.state.revision)
                        emptyList()
                    }

                    is StoreTrace.InputDiscarded -> {
                        val reason = if (trace.reason == DiscardReason.StoreClosed) ReceiptDiscard.StoreClosed else ReceiptDiscard.Other
                        finished(trace.input, release = true, ReceiptFinish.Discarded(reason))
                    }

                    is StoreTrace.ProcessingFinished -> {
                        finished(trace.input, release = false, ReceiptFinish.Processed(trace.outcome.receiptProcessing()))
                    }

                    StoreTrace.StoreClosed -> {
                        closed()
                    }

                    else -> {
                        emptyList()
                    }
                }
            }
        // Completion can resume an immediate caller. Never do that under tracking.
        completions.forEach { it() }
    }

    private fun accepted(
        id: InputId,
        kind: InputKind<MachineInput<A>>,
    ) {
        val current = registration
        if (kind is InputKind.Dispatch && current is Registration.Handoff && current.submission.input === kind.action) {
            val submission = current.submission
            if (submission.completion is ReceiptCompletion) receiptsEnabled = true
            submission.completion.attributed(id)
            submitted[id] = submission
        }
    }

    private fun closed(): List<() -> Unit> {
        // The core may emit StoreClosed *during* InputAccepted, before its dispatch
        // enqueues the cancelled input. Preserve that receipt for InputDiscarded.
        // Core guarantees a terminal trace for an accepted input; handoff failure
        // resolves separately. Ordinary Unit waiters retain their semantics.
        val active = registration
        val remaining =
            submitted.entries
                .filterNot { entry ->
                    active is Registration.Handoff && active.submission === entry.value && entry.value.completion is ReceiptCompletion
                }.map { it.key to it.value }
        remaining.forEach { (id, submission) ->
            submitted.remove(id)
            releaseReservation(submission)
        }
        return remaining.map { it.second.completion }.filter { it !== MachineStoreCompletion.Detached }.map { it.prepareFinish(ReceiptFinish.UnknownClosed) }
    }

    private fun finished(
        id: InputId,
        release: Boolean,
        finish: ReceiptFinish,
    ): List<() -> Unit> =
        submitted.remove(id)?.let {
            if (release) releaseReservation(it)
            if (it.completion === MachineStoreCompletion.Detached) emptyList() else listOf(it.completion.prepareFinish(finish))
        } ?: emptyList()

    // Called only while tracking is held, including discards that never started a handler.
    private fun releaseReservation(submission: MachineStoreSubmission<A>) {
        if (submission.counted) {
            submission.counted = false
            waiting--
        }
    }

    fun recordDecision(
        attribution: InputAttribution,
        outcome: DecisionOutcome,
    ) {
        if (receiptsEnabled) tracking.locked { attribution.correlate { submitted[it]?.completion?.decided(outcome) } }
    }

    fun dispatch(
        submission: MachineStoreSubmission<A>,
        dispatch: (MachineInput<A>) -> Unit,
    ) {
        tracking.locked { registration = Registration.Handoff(submission) }
        try {
            dispatch(submission.input)
        } finally {
            tracking.locked { registration = Registration.Idle() }
        }
    }

    /** Claim the immutable receipt before close can select a less precise terminal result. */
    fun prepareReceiptHandoffFailure(submission: MachineStoreSubmission<A>): () -> Unit =
        tracking.locked {
            check(submission.completion is ReceiptCompletion)
            submitted.entries.removeAll { it.value === submission }
            releaseReservation(submission)
            submission.completion.prepareFinish(ReceiptFinish.Processed(actron.developer.action.ReceiptProcessing.Failed))
        }

    fun failed(
        submission: MachineStoreSubmission<A>,
        failure: Throwable,
    ) {
        tracking.locked { submitted.entries.removeAll { it.value === submission } }
        submission.completion.fail(failure)
    }

    /** The caller holds the cut gate, so close and reservation are one ordered decision. */
    fun close(
        queued: List<MachineStoreSubmission<A>>,
        discardHandoffReservation: () -> Unit,
    ) {
        tracking.locked {
            waiting = 0
            queued.forEach { it.counted = false }
            discardHandoffReservation()
            submitted.values.forEach { it.counted = false }
        }
    }
}
