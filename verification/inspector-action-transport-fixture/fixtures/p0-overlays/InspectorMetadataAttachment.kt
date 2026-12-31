package actron.developer.inspector

import java.io.IOException

/** An attachment identity and the exact declaration vocabulary authorized by its owner. */
internal class InspectorMetadataDefinition(
    val instance: String,
    val definition: String,
    val version: String,
    nodes: Set<String>,
    val transitionCount: Int,
) {
    private val nodes = nodes.toSet()

    fun nodeIds(): Set<String> = nodes.toSet()

    init {
        require(instance.isNotBlank() && definition.isNotBlank() && version.isNotBlank())
        require(instance.length <= 128 && definition.length <= 128 && version.length <= 128)
        require(nodes.size in 1..128 && nodes.all { it.isNotBlank() && it.length <= 128 })
        require(transitionCount in 0..1024)
    }

    fun validate(frame: InspectorMetadataFrame) {
        require(frame.ordinal > 0)
        require(frame.active.isNotEmpty() && frame.active.size <= nodes.size)
        require(frame.active.toSet().size == frame.active.size && frame.active.all { it in nodes })
        require(frame.transitions.size <= transitionCount)
        require(frame.transitions == frame.transitions.distinct().sorted() && frame.transitions.all { it in 0 until transitionCount })
    }
}

/** Structural display only: no arbitrary model, action, command, context or serialization callback. */
internal data class InspectorMetadataFrame(
    val ordinal: Long,
    val active: List<String>,
    val transitions: List<Int>,
)

/** Host-side view of the existing Inspector poll; not an additional transport or consent protocol. */
internal sealed interface InspectorMetadataPoll {
    data class Ready(
        val frame: InspectorMetadataFrame,
    ) : InspectorMetadataPoll

    data class Drained(
        val through: Long,
    ) : InspectorMetadataPoll

    data object Closed : InspectorMetadataPoll
}

internal sealed interface InspectorMetadataRead {
    data class Attached(
        val definition: InspectorMetadataDefinition,
        val knownThrough: Long,
        val drainedThrough: Long,
        val frames: List<InspectorMetadataFrame>,
    ) : InspectorMetadataRead

    data object Closed : InspectorMetadataRead
}

internal class LiveDisplayWindow(
    private val definition: InspectorMetadataDefinition,
    private val capacity: Int = 64,
) {
    init {
        require(capacity in 1..64)
    }

    private val frames = ArrayDeque<InspectorMetadataFrame>()
    private var knownThrough = 0L
    private var drainedThrough = 0L

    fun observe(frame: InspectorMetadataFrame) {
        definition.validate(frame)
        require(frame.ordinal > knownThrough)
        if (frames.size == capacity) frames.removeFirst()
        frames.addLast(frame.copy(active = frame.active.toList(), transitions = frame.transitions.toList()))
        knownThrough = frame.ordinal
    }

    fun drained(through: Long) {
        require(through >= knownThrough)
        knownThrough = through
        drainedThrough = through
    }

    fun view(): InspectorMetadataRead.Attached =
        InspectorMetadataRead.Attached(
            definition,
            knownThrough,
            drainedThrough,
            frames.map { it.copy(active = it.active.toList(), transitions = it.transitions.toList()) },
        )
}

/**
 * Read-side attachment granted by the existing Inspector owner, not a way to request or grant
 * permission. The owner provisions an already-authorized poll capability and its release.
 * There is no app dispatcher, transport, or arbitrary payload callback here.
 */
internal class OwnerApprovedMetadataAttachment(
    val definition: InspectorMetadataDefinition,
    capacity: Int = 64,
    private val poll: () -> InspectorMetadataPoll,
    private val release: () -> Unit,
) : AutoCloseable {
    private var session: Session = Session.Attached(LiveDisplayWindow(definition, capacity))
    private var revoked: () -> Unit = {}
    private var registered = false

    /** Local action authority hook, never a network or application callback. */
    @Synchronized
    fun onRevoked(listener: () -> Unit) {
        check(!registered)
        registered = true
        if (session is Session.Attached) revoked = listener else listener()
    }

    @Synchronized
    fun read(): InspectorMetadataRead {
        val current = session
        if (current !is Session.Attached) return InspectorMetadataRead.Closed
        return try {
            // Bounded demand, even if the underlying source is always busy.
            repeat(2) {
                when (val update = poll()) {
                    is InspectorMetadataPoll.Ready -> {
                        current.window.observe(update.frame)
                    }

                    is InspectorMetadataPoll.Drained -> {
                        current.window.drained(update.through)
                        return current.window.view()
                    }

                    InspectorMetadataPoll.Closed -> {
                        return disconnected()
                    }
                }
            }
            current.window.view()
        } catch (_: IOException) {
            disconnected()
        } catch (_: IllegalArgumentException) {
            disconnected()
        }
    }

    @Synchronized
    override fun close() {
        disconnected()
    }

    private fun disconnected(): InspectorMetadataRead.Closed {
        if (session is Session.Attached) {
            session = Session.Closed
            revoked()
            revoked = {}
            // Terminal before the owner release runs; failed release cannot expose old content.
            runCatching { release() }
        }
        return InspectorMetadataRead.Closed
    }

    private sealed interface Session {
        data class Attached(
            val window: LiveDisplayWindow,
        ) : Session

        data object Closed : Session
    }
}
