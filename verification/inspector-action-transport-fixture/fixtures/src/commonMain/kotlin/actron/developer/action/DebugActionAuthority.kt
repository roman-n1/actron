package actron.developer.action

import actron.core.Action
import actron.statechart.machine.Admission
import actron.statechart.machine.MachineStoreGate
import actron.statechart.machine.MachineStoreQueue
import actron.statechart.machine.MachineStoreSubmission
import actron.statechart.machine.ReceiptCompletion

/** An unforgeable-by-value, local owner decision. Never transported or serialized. */
internal class DebugWriteGrant

/**
 * One selected Store's write cut. The grant gate encloses only local bounded metadata and
 * the existing atomic queue reservation. It cannot run a decoder, clock, observer, Store
 * callback, network operation or completion. Queue cut -> tracking never acquires this gate.
 */
internal class DebugActionAuthority(
    private val instance: String,
    private val maxOutstanding: Int,
) {
    private sealed interface State {
        data object Idle : State

        class Active(
            val grant: DebugWriteGrant,
            var next: Int = 1,
        ) : State

        data object Closed : State
    }

    private val gate = MachineStoreGate()
    private var state: State = State.Idle
    private val outstanding = mutableListOf<MachineReceiptTicket>()
    private val terminal = ArrayDeque<MachineReceiptTicket>()

    init {
        require(debugIdentifier(instance) && maxOutstanding in 1..16)
    }

    /** Local owner only; never inferred from read approval, reconnect or a peer request. */
    fun grant(): DebugWriteGrant =
        gate.locked {
            check(state === State.Idle)
            val grant = DebugWriteGrant()
            state = State.Active(grant)
            grant
        }

    fun revoke(grant: DebugWriteGrant): Boolean =
        gate.locked {
            val current = state
            if (current !is State.Active || current.grant !== grant) return@locked false
            state = State.Idle
            true
        }

    fun close() {
        gate.locked { state = State.Closed }
    }

    /** Merely avoids calling application code for a stale/unauthorized request; never authoritative. */
    fun mayPrepare(
        grant: DebugWriteGrant,
        selected: String,
        sequence: Int,
    ): Boolean = gate.locked { allowed(grant, selected, sequence) }

    private fun allowed(
        grant: DebugWriteGrant,
        selected: String,
        sequence: Int,
    ): Boolean {
        val current = state
        return current is State.Active && current.grant === grant &&
            selected == instance && sequence in 1..MAX_REQUESTS && current.next == sequence
    }

    /** Definitive grant/replay/queue cut. No callback parameter or caller-controlled object comparison. */
    fun <A : Action> reserve(
        grant: DebugWriteGrant,
        selected: String,
        sequence: Int,
        queue: MachineStoreQueue<A>,
        submission: MachineStoreSubmission<A>,
    ): ReceiptAdmission =
        gate.locked {
            if (!allowed(grant, selected, sequence)) return@locked ReceiptAdmission.Denied
            val current = state
            check(current is State.Active)
            // Every authorized final attempt consumes its sequence, including bounded rejection.
            // The grant expires at a finite high-water mark, so eviction cannot permit replay.
            current.next++
            collectCompleted()
            if (outstanding.size >= maxOutstanding) return@locked ReceiptAdmission.OutstandingLimit
            val completion = submission.completion
            check(completion is ReceiptCompletion)
            val ticket = completion.ticket
            when (val admission = queue.submit(submission)) {
                Admission.Accepted -> {
                    outstanding += ticket
                    ReceiptAdmission.Accepted(ticket)
                }

                is Admission.Rejected -> {
                    ReceiptAdmission.Rejected(admission.pending, admission.limit)
                }

                Admission.Closed -> {
                    ReceiptAdmission.Closed
                }
            }
        }

    private fun collectCompleted() {
        val iterator = outstanding.iterator()
        while (iterator.hasNext()) {
            val ticket = iterator.next()
            if (ticket.isComplete) {
                iterator.remove()
                if (terminal.size == MAX_TERMINAL) terminal.removeFirst()
                terminal.addLast(ticket)
            }
        }
    }

    /** Local owner audit only. Peer delivery is NOT implemented by this standalone slice. */
    fun ownerTickets(): List<MachineReceiptTicket> =
        gate.locked {
            collectCompleted()
            terminal.toList() + outstanding.toList()
        }

    private companion object {
        const val MAX_REQUESTS = 256
        const val MAX_TERMINAL = 16
    }
}

private val DEBUG_IDENTIFIER = Regex("[A-Za-z0-9_./:-]{1,64}")

internal fun debugIdentifier(value: String): Boolean = DEBUG_IDENTIFIER.matches(value)
