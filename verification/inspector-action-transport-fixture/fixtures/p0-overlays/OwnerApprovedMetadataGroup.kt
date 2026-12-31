package actron.developer.inspector

/**
 * One finite, owner-provided set of already-authorized reads. It neither requests
 * nor grants consent, discovers Stores globally, nor accepts actions. Each
 * attachment keeps its own read/close boundary; discovery is not an atomic
 * snapshot of all machines. No attachment may be reused across groups.
 */
internal class OwnerApprovedMetadataGroup(
    attachments: List<OwnerApprovedMetadataAttachment>,
) : AutoCloseable {
    private val byInstance: Map<String, OwnerApprovedMetadataAttachment>

    init {
        require(attachments.size <= 8)
        byInstance = attachments.associateBy { it.definition.instance }
        require(byInstance.size == attachments.size)
    }

    /** Attach a local metadata-only revocation hook before enabling action authority. */
    fun onRevoked(listener: (String) -> Unit) {
        for ((instance, attachment) in byInstance) attachment.onRevoked { listener(instance) }
    }

    /** Inspect only currently admitted attachments. Each read is already bounded. */
    fun discover(): List<InspectorMetadataDefinition> = snapshot().map { it.definition }

    fun snapshot(): List<InspectorMetadataRead.Attached> =
        buildList {
            for (attachment in byInstance.values) {
                val current = attachment.read()
                if (current is InspectorMetadataRead.Attached) add(current)
            }
        }

    fun read(instance: String): InspectorMetadataRead {
        for ((key, attachment) in byInstance) {
            if (key == instance) return attachment.read()
        }
        return InspectorMetadataRead.Closed
    }

    /** Only the local owner may revoke one instance; unrelated attachments remain usable. */
    fun revoke(instance: String) {
        for ((key, attachment) in byInstance) if (key == instance) attachment.close()
    }

    override fun close() {
        for (attachment in byInstance.values) attachment.close()
    }
}
