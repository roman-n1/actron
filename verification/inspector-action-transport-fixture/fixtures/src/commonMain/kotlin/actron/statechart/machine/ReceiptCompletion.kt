@file:OptIn(actron.core.InternalActronApi::class)

package actron.statechart.machine

import actron.core.InputAttribution
import actron.core.InputId
import actron.developer.action.MachineReceiptTicket
import actron.developer.action.MachineTerminalReceipt
import actron.developer.action.ReceiptFinish
import actron.developer.action.ReceiptProcessing
import kotlinx.coroutines.CompletableDeferred

/** Evidence fields are written under MachineStoreWork's tracking gate. Capture the immutable
 * result before releasing that gate; complete the waiter only outside it. */
internal class ReceiptCompletion : MachineStoreCompletion {
    private val deferred = CompletableDeferred<MachineTerminalReceipt>()
    private var attribution: InputAttribution = InputAttribution.Unattributed
    private var decision: DecisionEvidence = DecisionEvidence.NoTerminalDecision
    private var commit: CommitEvidence = CommitEvidence.Missing
    private var terminalSelected = false

    val ticket = MachineReceiptTicket(deferred)

    override fun attributed(input: InputId) {
        attribution = input
    }

    override fun decided(outcome: DecisionOutcome) {
        decision =
            when (outcome) {
                DecisionOutcome.Handled -> DecisionEvidence.NoTerminalDecision
                is DecisionOutcome.Ignored -> DecisionEvidence.Ignored(outcome.reason)
                is DecisionOutcome.Failed -> DecisionEvidence.Failed
            }
    }

    override fun committed(revision: Long) {
        commit = CommitEvidence.Observed(revision)
    }

    override fun prepareFinish(finish: ReceiptFinish): () -> Unit {
        if (terminalSelected) return {}
        terminalSelected = true
        val result = terminal(finish)
        return { deferred.complete(result) }
    }

    override fun complete() = prepareFinish(ReceiptFinish.UnknownClosed)()

    override fun fail(error: Throwable) = prepareFinish(ReceiptFinish.Processed(ReceiptProcessing.Failed))()

    private fun terminal(finish: ReceiptFinish): MachineTerminalReceipt {
        val processing =
            if (finish is ReceiptFinish.Processed) finish.processing else ReceiptProcessing.Unknown
        val id = attribution
        val committed = commit
        // The core commit precedes publication. Even a cancelled later step cannot undo it.
        if (id is InputId && committed is CommitEvidence.Observed) return MachineTerminalReceipt.Committed(id, committed.revision, processing)
        if (finish is ReceiptFinish.Discarded) return MachineTerminalReceipt.Discarded(id, finish.reason)
        if (id is InputId) {
            when (val observed = decision) {
                is DecisionEvidence.Ignored -> return MachineTerminalReceipt.Ignored(id, observed.reason, processing)
                DecisionEvidence.Failed -> return MachineTerminalReceipt.Failed(id, processing)
                else -> Unit
            }
        }
        // A computed Handled decision without an observed core commit is not a successful receipt.
        return MachineTerminalReceipt.Unknown(id, processing)
    }

    private sealed interface DecisionEvidence {
        data object NoTerminalDecision : DecisionEvidence

        data class Ignored(
            val reason: IgnoreReason,
        ) : DecisionEvidence

        data object Failed : DecisionEvidence
    }

    private sealed interface CommitEvidence {
        data object Missing : CommitEvidence

        data class Observed(
            val revision: Long,
        ) : CommitEvidence
    }
}
