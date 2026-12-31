@file:OptIn(actron.core.InternalActronApi::class)

package actron.developer.action

import actron.core.InputAttribution
import actron.core.InputId
import actron.core.ProcessingOutcome
import actron.statechart.machine.IgnoreReason
import kotlinx.coroutines.CompletableDeferred

/** Internal prototype for an owner-selected submission, not a remote action or public dispatch API. */
internal sealed interface ReceiptAdmission {
    data class Accepted(
        val ticket: MachineReceiptTicket,
    ) : ReceiptAdmission

    data class Rejected(
        val pending: Int,
        val limit: Int,
    ) : ReceiptAdmission

    data object Closed : ReceiptAdmission

    data object Denied : ReceiptAdmission

    data object Invalid : ReceiptAdmission

    data object PreparationFailed : ReceiptAdmission

    data object OutstandingLimit : ReceiptAdmission
}

/** Awaiting or cancelling a waiter does not withdraw the already admitted input. */
internal class MachineReceiptTicket(
    private val deferred: CompletableDeferred<MachineTerminalReceipt>,
) {
    val isComplete: Boolean get() = deferred.isCompleted

    suspend fun await(): MachineTerminalReceipt = deferred.await()
}

internal enum class ReceiptProcessing {
    Completed,
    Recovered,
    Failed,
    Cancelled,
    Unknown,
}

internal enum class ReceiptDiscard {
    BeforeHandoff,
    StoreClosed,
    Other,
}

/** No raw action, snapshot, Throwable, command payload or failure message crosses this boundary. */
internal sealed interface MachineTerminalReceipt {
    data class Committed(
        val input: InputId,
        val revision: Long,
        val processing: ReceiptProcessing,
    ) : MachineTerminalReceipt

    data class Ignored(
        val input: InputId,
        val reason: IgnoreReason,
        val processing: ReceiptProcessing,
    ) : MachineTerminalReceipt

    data class Failed(
        val input: InputId,
        val processing: ReceiptProcessing,
    ) : MachineTerminalReceipt

    data class Discarded(
        val attribution: InputAttribution,
        val reason: ReceiptDiscard,
    ) : MachineTerminalReceipt

    data class Unknown(
        val attribution: InputAttribution,
        val processing: ReceiptProcessing,
    ) : MachineTerminalReceipt
}

internal sealed interface ReceiptFinish {
    data class Processed(
        val processing: ReceiptProcessing,
    ) : ReceiptFinish

    data class Discarded(
        val reason: ReceiptDiscard,
    ) : ReceiptFinish

    data object UnknownClosed : ReceiptFinish
}

internal fun ProcessingOutcome.receiptProcessing(): ReceiptProcessing =
    when (this) {
        is ProcessingOutcome.Handled, ProcessingOutcome.Unchanged, ProcessingOutcome.Ignored -> ReceiptProcessing.Completed
        is ProcessingOutcome.Recovered -> ReceiptProcessing.Recovered
        is ProcessingOutcome.Failed -> ReceiptProcessing.Failed
        ProcessingOutcome.Cancelled -> ReceiptProcessing.Cancelled
    }
