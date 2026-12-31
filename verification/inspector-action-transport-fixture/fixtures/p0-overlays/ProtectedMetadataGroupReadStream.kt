package actron.developer.inspector

import actron.developer.action.ProtectedActionSession
import actron.developer.session.ProtectedReadStream
import java.io.DataInputStream
import javax.net.ssl.SSLSocket

/** Same protected read lifecycle as Weather, with one bounded length-prefixed structural response. */
internal object ProtectedMetadataGroupReadStream {
    fun serve(
        socket: SSLSocket,
        approve: (MetadataReadRequest) -> Boolean,
        ownerGrant: () -> MetadataOwnerGrant,
        actions: ProtectedActionSession = ProtectedActionSession(),
    ) = ProtectedReadStream.serve(socket, clientProvider = false, { metadataReadSession(ownerGrant, actions.enabled) }, approve, idleTimeoutMillis = 30_000, actions = actions) { output, bytes ->
        require(bytes.size in 1..MAX_METADATA_BYTES)
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    fun read(input: DataInputStream): ByteArray {
        val length = input.readInt()
        require(length in 1..MAX_METADATA_BYTES)
        return ByteArray(length).also(input::readFully)
    }
}
