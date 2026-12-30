package actron.developer.inspector

import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Private developer host bridge: connect to receive a single bounded view, never send a command. */
internal class PrivateMcpReadBridge(
    createFolder: () -> Path = { requireNotNull(Files.createTempDirectory("actron-mcp-live-")) },
    openListener: () -> ServerSocketChannel = { requireNotNull(ServerSocketChannel.open(StandardProtocolFamily.UNIX)) },
    private val snapshot: () -> ByteArray,
) : AutoCloseable {
    private val folder = createFolder()
    val path: Path = folder.resolve("view.sock")
    private val listener =
        runCatching { openListener() }
            .onFailure { failure -> runCatching { removeFiles() }.onFailure { failure.addSuppressed(it) } }
            .getOrThrow()
    private val worker = FutureTask<Unit>(::serve)

    init {
        runCatching {
            listener.bind(UnixDomainSocketAddress.of(path))
            Thread(worker, "actron-private-mcp-reader").start()
        }.onFailure { failure ->
            runCatching { listener.close() }.onFailure { failure.addSuppressed(it) }
            runCatching { removeFiles() }.onFailure { failure.addSuppressed(it) }
        }.getOrThrow()
    }

    private fun serve() {
        try {
            while (listener.isOpen) {
                requireNotNull(listener.accept()).use { peer ->
                    try {
                        writeSnapshot(peer)
                    } catch (_: IOException) {
                        // A stalled/disconnected reader cannot hold the next reader or the Store.
                    }
                }
            }
        } catch (failure: ClosedChannelException) {
            if (listener.isOpen) throw failure
        }
    }

    private fun writeSnapshot(peer: SocketChannel) {
        val bytes = snapshot()
        // Refuse this complete view before writing any bytes; a legal aggregate can
        // exceed the wire budget. Do not kill the listener or truncate its history.
        if (bytes.size <= 64 * 1024) writeBounded(peer, ByteBuffer.wrap(bytes))
    }

    private fun writeBounded(
        peer: SocketChannel,
        bytes: ByteBuffer,
    ) {
        peer.configureBlocking(false)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        requireNotNull(Selector.open()).use { selector ->
            peer.register(selector, SelectionKey.OP_WRITE)
            while (bytes.hasRemaining()) {
                if (System.nanoTime() >= deadline) throw IOException("Synthetic viewer bridge write deadline")
                if (peer.write(bytes) == 0) {
                    selector.select(100)
                    selector.selectedKeys().clear()
                }
            }
        }
    }

    override fun close() {
        try {
            listener.close()
            worker.get(15, TimeUnit.SECONDS)
        } finally {
            removeFiles()
        }
    }

    private fun removeFiles() {
        Files.deleteIfExists(path)
        Files.deleteIfExists(folder)
    }
}
