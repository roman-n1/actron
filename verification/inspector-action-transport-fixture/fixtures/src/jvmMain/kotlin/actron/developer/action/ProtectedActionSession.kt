@file:OptIn(actron.core.InternalActronApi::class)

package actron.developer.action

import actron.core.Action
import actron.core.InputAttribution
import actron.core.InputId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.IOException

/** Only a composition-root typed codec can construct this capability. No general dispatcher. */
internal class TransportBinding<A : Action>(
    private val binding: DebugActionBinding<A>,
) {
    fun grant(): DebugWriteGrant = binding.ownerGrant()

    fun revoke(grant: DebugWriteGrant): Boolean = binding.ownerRevoke(grant)

    fun offer(
        grant: DebugWriteGrant,
        request: TypedRequest,
    ): ReceiptAdmission = binding.offer(grant, request.instance, request.sequence, request.action, request.payload)
}

internal data class TypedRequest(
    val generation: Int,
    val instance: String,
    val sequence: Int,
    val action: String,
    val payload: ByteArray,
)

internal data class RequestIdentity(
    val generation: Int,
    val instance: String,
    val sequence: Int,
)

/** One connection, one read selection, one explicit owner-local write grant at a time. */
internal class ProtectedActionSession(
    private val bindings: Map<String, TransportBinding<*>> = emptyMap(),
    private val connectionId: Int = 0,
    private val ledger: OwnerActionLedger = OwnerActionLedger(),
    private val beforeWireWrite: () -> Unit = {},
    private val beforeReadPublish: () -> Unit = {},
) {
    private val gate = Any()
    private var negotiated = false
    private var terminal = false
    private val readInstances = mutableSetOf<String>()
    private val revokedReads = mutableSetOf<String>()
    private var generation = 0
    private var active: GrantState = GrantState.Idle
    private var sending: SendState = SendState.Idle
    val enabled: Boolean get() = bindings.isNotEmpty()

    init {
        require(bindings.size <= 8 && bindings.keys.all(::debugIdentifier) && (!enabled || connectionId > 0))
    }

    private sealed interface GrantState {
        data object Idle : GrantState

        data class Active(
            val generation: Int,
            val instance: String,
            val grant: DebugWriteGrant,
            val binding: TransportBinding<*>,
        ) : GrantState
    }

    private sealed interface SendState {
        data object Idle : SendState

        data class Selected(
            val generation: Int,
        ) : SendState
    }

    /** Called only by the authenticated read stream; version 3 never enables actions. */
    fun negotiated(version: Int) =
        synchronized(gate) {
            if (!terminal) negotiated = enabled && version == 4
        }

    fun negotiatedWrites(): Boolean = synchronized(gate) { negotiated && !terminal }

    fun witnessBeforeReadPublish() = beforeReadPublish()

    fun readAttached(instances: List<String>) =
        synchronized(gate) {
            if (!terminal && negotiated) readInstances.addAll(instances.filter { it in bindings && it !in revokedReads })
        }

    /** This API is owned by local UI/owner fixture only, never by a peer or MCP tool. */
    fun ownerGrant(instance: String): Int =
        synchronized(gate) {
            if (terminal || !negotiated || instance !in readInstances || instance !in bindings ||
                active != GrantState.Idle || generation >= 256
            ) {
                return@synchronized 0
            }
            val binding = bindings.getValue(instance)
            val grant = binding.grant()
            generation++
            active = GrantState.Active(generation, instance, grant, binding)
            generation
        }

    /** Invalidate the underlying queue-reservation grant while holding the session metadata cut.
     * Return true only if a reply was already selected for send; caller may abort that transport.
     * No I/O, decoder, clock or user callback runs here. */
    fun ownerRevokeWrite(): Boolean = synchronized(gate) { invalidate() }

    fun ownerRevokeRead(instance: String): Boolean =
        synchronized(gate) {
            if (instance in bindings) revokedReads.add(instance)
            readInstances.remove(instance)
            val current = active
            if (current is GrantState.Active && current.instance == instance) invalidate() else false
        }

    fun close(): Boolean =
        synchronized(gate) {
            terminal = true
            readInstances.clear()
            invalidate()
        }

    private fun invalidate(): Boolean {
        val current = active
        active = GrantState.Idle
        if (current !is GrantState.Active) return false
        current.binding.revoke(current.grant)
        val delivery = sending
        val abort = delivery is SendState.Selected && delivery.generation == current.generation
        if (abort) {
            // Terminal at the same authority cut: no new grant can appear before transport abort.
            terminal = true
            readInstances.clear()
        }
        return abort
    }

    private fun exact(identity: RequestIdentity): GrantState =
        synchronized(gate) {
            val current = active
            if (terminal || current !is GrantState.Active || identity.generation != current.generation ||
                identity.instance != current.instance || identity.sequence !in 1..256
            ) {
                GrantState.Idle
            } else {
                current
            }
        }

    private fun capability(): ActionReply =
        synchronized(gate) {
            val current = active
            if (current !is GrantState.Active || terminal) return@synchronized ActionReply.Denied
            ActionReply.Guarded(
                current.generation,
                buildJsonObject {
                    put("status", "granted")
                    put("generation", current.generation)
                    put("instance", current.instance)
                },
            )
        }

    /** Parsing happens on the transport reader, before the asynchronous preparation worker. */
    fun prepare(
        op: Int,
        input: DataInputStream,
    ): () -> ActionReply =
        when (op) {
            2 -> {
                ::capability
            }

            3 -> {
                val identity = readIdentity(input)
                val action = readIdentifier(input)
                val size = input.readInt()
                if (size !in 0..4096) throw IOException("Invalid action frame")
                val payload = ByteArray(size).also(input::readFully)
                val request = TypedRequest(identity.generation, identity.instance, identity.sequence, action, payload)
                val execute: () -> ActionReply = { offer(request) }
                execute
            }

            4 -> {
                val identity = readIdentity(input)
                val execute: () -> ActionReply = { poll(identity) }
                execute
            }

            else -> {
                throw IOException("Unsupported action demand")
            }
        }

    private fun offer(request: TypedRequest): ActionReply {
        val identity = RequestIdentity(request.generation, request.instance, request.sequence)
        val current = exact(identity)
        if (current !is GrantState.Active) return ActionReply.Denied
        // Actual binding revalidates the opaque grant atomically with the single Store queue.
        // In particular no session metadata gate is held across decoding, clock or handoff.
        val result = current.binding.offer(current.grant, request)
        if (result is ReceiptAdmission.Accepted) ledger.retain(OwnerActionRecord(connectionId, identity, result.ticket))
        val value =
            when (result) {
                is ReceiptAdmission.Accepted -> "accepted"
                is ReceiptAdmission.Rejected -> "full"
                ReceiptAdmission.Closed -> "closed"
                ReceiptAdmission.Denied -> "denied"
                ReceiptAdmission.Invalid -> "invalid"
                ReceiptAdmission.PreparationFailed -> "preparation_failed"
                ReceiptAdmission.OutstandingLimit -> "outstanding_limit"
            }
        return guard(identity, value)
    }

    fun ownerRecords(): List<OwnerActionRecord> = ledger.snapshot()

    fun ownerWriteActive(): Boolean = synchronized(gate) { active is GrantState.Active }

    private fun poll(identity: RequestIdentity): ActionReply {
        if (exact(identity) !is GrantState.Active) return ActionReply.Denied
        val matching = ledger.snapshot().filter { it.connectionId == connectionId && it.identity == identity }
        if (matching.size != 1) return guard(identity, "unavailable")
        val selected = matching.single()
        if (!selected.ticket.isComplete) return guard(identity, "pending")
        val terminalResult = runBlocking { selected.ticket.await() }
        val payload = terminalJson(identity, terminalResult)
        return ActionReply.Guarded(identity.generation, payload)
    }

    private fun guard(
        identity: RequestIdentity,
        status: String,
    ): ActionReply =
        ActionReply.Guarded(
            identity.generation,
            buildJsonObject {
                put("status", status)
                put("generation", identity.generation)
                put("instance", identity.instance)
                put("sequence", identity.sequence)
            },
        )

    /** Select one outbound action reply under the exact generation cut; actual I/O occurs outside.
     * A revoke before this cut produces neutral denial. Bytes already selected/sent cannot be
     * recalled; owner revoke aborts an in-flight selected reply outside the gate. */
    fun select(reply: ActionReply): JsonObject =
        synchronized(gate) {
            val current = active
            if (reply !is ActionReply.Guarded || terminal || current !is GrantState.Active || current.generation != reply.generation) {
                return@synchronized buildJsonObject { put("status", "denied") }
            }
            check(sending == SendState.Idle)
            sending = SendState.Selected(current.generation)
            reply.value
        }

    fun witnessBeforeWireWrite() = beforeWireWrite()

    fun sent() = synchronized(gate) { sending = SendState.Idle }

    private companion object {
        fun readIdentity(input: DataInputStream): RequestIdentity {
            val generation = input.readInt()
            val instance = readIdentifier(input)
            val sequence = input.readInt()
            if (generation !in 1..256 || sequence !in 1..256) throw IOException("Invalid action identity")
            return RequestIdentity(generation, instance, sequence)
        }

        fun readIdentifier(input: DataInputStream): String {
            val length = input.readUnsignedByte()
            if (length !in 1..64) throw IOException("Invalid action identifier")
            val data = ByteArray(length).also(input::readFully)
            if (data.any { it.toInt() !in 0..127 }) throw IOException("Invalid action identifier")
            val text = data.decodeToString()
            if (!debugIdentifier(text)) throw IOException("Invalid action identifier")
            return text
        }

        fun terminalJson(
            identity: RequestIdentity,
            result: MachineTerminalReceipt,
        ): JsonObject =
            buildJsonObject {
                put("generation", identity.generation)
                put("instance", identity.instance)
                put("sequence", identity.sequence)

                fun attribution(id: InputAttribution) {
                    if (id is InputId) put("input", id.value.toString()) else put("attribution", "unattributed")
                }
                when (result) {
                    is MachineTerminalReceipt.Committed -> {
                        put("status", "committed")
                        attribution(result.input)
                        put("revision", result.revision.toString())
                        put("processing", result.processing.name)
                    }

                    is MachineTerminalReceipt.Ignored -> {
                        put("status", "ignored")
                        attribution(result.input)
                        put("reason", result.reason.name)
                        put("processing", result.processing.name)
                    }

                    is MachineTerminalReceipt.Failed -> {
                        put("status", "failed")
                        attribution(result.input)
                        put("processing", result.processing.name)
                    }

                    is MachineTerminalReceipt.Discarded -> {
                        put("status", "discarded")
                        attribution(result.attribution)
                        put("reason", result.reason.name)
                    }

                    is MachineTerminalReceipt.Unknown -> {
                        put("status", "unknown")
                        attribution(result.attribution)
                        put("processing", result.processing.name)
                    }
                }
            }
    }
}

/** Owner-local, composition-root lifetime. Records from disconnected connections remain
 * correlated and bounded; no peer sees another connection's receipt. */
internal data class OwnerActionRecord(
    val connectionId: Int,
    val identity: RequestIdentity,
    val ticket: MachineReceiptTicket,
)

internal class OwnerActionLedger {
    private val gate = Any()
    private val records = ArrayDeque<OwnerActionRecord>()

    fun retain(record: OwnerActionRecord) =
        synchronized(gate) {
            prune()
            check(records.size < 144)
            records.addLast(record)
        }

    fun snapshot(): List<OwnerActionRecord> =
        synchronized(gate) {
            prune()
            records.toList()
        }

    private fun prune() {
        var complete = records.count { it.ticket.isComplete }
        val iterator = records.iterator()
        while (complete >= 16 && iterator.hasNext()) {
            if (iterator.next().ticket.isComplete) {
                iterator.remove()
                complete--
            }
        }
    }
}

internal sealed interface ActionReply {
    data object Denied : ActionReply

    data class Guarded(
        val generation: Int,
        val value: JsonObject,
    ) : ActionReply
}
