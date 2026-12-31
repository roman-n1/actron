package actron.developer.action

import actron.core.Action

internal sealed interface DecodedAction<out A : Action> {
    data class Accepted<A : Action>(
        val action: A,
    ) : DecodedAction<A>

    data object Invalid : DecodedAction<Nothing>
}

/** Explicit typed codec owned by the selected application's composition root. */
internal class DebugActionCodec<A : Action>(
    val id: String,
    val decode: (ByteArray) -> DecodedAction<A>,
)

/** No read attachment, listener, remote protocol, discovery or reflection. Local seam only. */
internal class DebugActionBinding<A : Action>(
    instance: String,
    codecs: List<DebugActionCodec<A>>,
    maxOutstanding: Int,
    private val submit: (DebugActionAuthority, DebugWriteGrant, String, Int, A) -> ReceiptAdmission,
) : AutoCloseable {
    private val authority = DebugActionAuthority(instance, maxOutstanding)
    private val allowlist: Map<String, DebugActionCodec<A>>

    init {
        require(codecs.size in 1..8 && codecs.all { debugIdentifier(it.id) })
        require(codecs.map { it.id }.distinct().size == codecs.size)
        allowlist = codecs.associateBy { it.id }
    }

    fun ownerGrant(): DebugWriteGrant = authority.grant()

    fun ownerRevoke(grant: DebugWriteGrant): Boolean = authority.revoke(grant)

    fun ownerTickets(): List<MachineReceiptTicket> = authority.ownerTickets()

    override fun close() = authority.close()

    fun offer(
        grant: DebugWriteGrant,
        instance: String,
        sequence: Int,
        id: String,
        payload: ByteArray,
    ): ReceiptAdmission {
        if (!authority.mayPrepare(grant, instance, sequence)) return ReceiptAdmission.Denied
        if (!debugIdentifier(id) || payload.size > MAX_PAYLOAD || id !in allowlist) return ReceiptAdmission.Invalid
        val decoded =
            try {
                allowlist.getValue(id).decode(payload.copyOf())
            } catch (_: Exception) {
                return ReceiptAdmission.PreparationFailed
            }
        if (decoded !is DecodedAction.Accepted) return ReceiptAdmission.Invalid
        // The real MachineStore stamps and submits; no extra action queue or guessed InputId.
        return submit(authority, grant, instance, sequence, decoded.action)
    }

    private companion object {
        const val MAX_PAYLOAD = 4_096
    }
}
