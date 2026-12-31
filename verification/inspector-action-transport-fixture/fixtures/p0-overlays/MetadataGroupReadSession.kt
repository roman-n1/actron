package actron.developer.inspector

import actron.developer.session.ReadOnlyMessageSession
import actron.developer.session.ReadSessionAttach
import actron.developer.session.ReadSessionEndpoint
import actron.developer.session.ReadSessionReply
import actron.developer.session.ReadSessionRequest
import actron.developer.session.ReadSessionSource

internal const val METADATA_READ_VERSION = 3
internal const val MAX_METADATA_BYTES = 64 * 1024

/** An opaque identity for a single local owner decision. */
internal class MetadataReadRequest

internal typealias MetadataReadSession = ReadOnlyMessageSession<MetadataReadRequest>

/** Acquisition can be revoked while the application prepares its owner-approved group. */
internal sealed interface MetadataOwnerGrant {
    data class Granted(
        val group: OwnerApprovedMetadataGroup,
    ) : MetadataOwnerGrant

    data object Denied : MetadataOwnerGrant
}

/** Each connection gets a fresh factory. Only the exact local grant invokes it. */
internal fun metadataReadSession(
    ownerGrant: () -> MetadataOwnerGrant,
    actionEnabled: Boolean = false,
): MetadataReadSession = ReadOnlyMessageSession(MetadataReadEndpoint(ownerGrant, actionEnabled))

private class MetadataReadEndpoint(
    private val ownerGrant: () -> MetadataOwnerGrant,
    private val actionEnabled: Boolean,
) : ReadSessionEndpoint<MetadataReadRequest> {
    override fun request(version: Int): ReadSessionRequest<MetadataReadRequest> = if (version == METADATA_READ_VERSION || (actionEnabled && version == 4)) ReadSessionRequest.Pending(MetadataReadRequest()) else ReadSessionRequest.Denied

    override fun allow(request: MetadataReadRequest): ReadSessionAttach =
        when (val grant = ownerGrant()) {
            is MetadataOwnerGrant.Granted -> ReadSessionAttach.Owned(MetadataReadSource(grant.group))
            MetadataOwnerGrant.Denied -> ReadSessionAttach.Denied
        }

    override fun cancel(request: MetadataReadRequest) = Unit
}

private class MetadataReadSource(
    private val group: OwnerApprovedMetadataGroup,
) : ReadSessionSource {
    override fun next(): ReadSessionReply {
        val bytes = MetadataGroupWire.snapshot(MetadataGroupSlot.Attached(group)).toString().encodeToByteArray()
        return if (bytes.size <= MAX_METADATA_BYTES) {
            ReadSessionReply.Frame(bytes)
        } else {
            val closed = MetadataGroupWire.snapshot(MetadataGroupSlot.Closed).toString().encodeToByteArray()
            ReadSessionReply.FinalFrame(closed)
        }
    }

    override fun close() = group.close()
}
