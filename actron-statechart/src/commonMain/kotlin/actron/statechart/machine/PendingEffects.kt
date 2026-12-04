package actron.statechart.machine

import actron.core.Event
import kotlinx.coroutines.flow.Flow

/**
 * The effects retained by a live Store until acknowledged or discarded by policy.
 * Transient effects are not kept here. If a UI subscriber leaves before acknowledgement, a later
 * one can receive the same effect again, subject to the retry budget. The Store owns these
 * effects; an acknowledgement does not make an external UI operation exactly-once.
 *
 * Ordinary saved state does not persist effects across process death. In-memory executor
 * checkpoints can retain them, but disk checkpoint encoding rejects unacknowledged effects.
 */
interface PendingEffects<E : Event> {
    /** Effects waiting or being handled, oldest first. */
    val pending: List<PendingEffect<E>>

    /**
     * Receives deliveries sequentially, oldest first. Multiple subscribers share the effects;
     * a delivery goes to one of them. If that subscriber is cancelled without acknowledging it,
     * the effect can be delivered again.
     */
    fun subscribe(): Flow<Delivery<E>>

    /** Acknowledges [id], returning false if it is no longer pending. */
    fun acknowledge(id: EffectId): Boolean
}

/** The live Store's effects that are waiting for acknowledgement. */
@Suppress("DEPRECATION") // Keep the getter required by existing MachineStore implementations.
val <E : Event> MachineStore<*, *, *, E>.pendingEffects: PendingEffects<E>
    get() = mailbox

/** The invoked Store's pending parent effects. Child events are routed inside the composition. */
@Suppress("DEPRECATION") // Keep the getter required by existing InvokedMachineStore implementations.
val <E : Event> InvokedMachineStore<*, *, *, E, *, *, *, *>.pendingEffects: PendingEffects<E>
    get() = mailbox
