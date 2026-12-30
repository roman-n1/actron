package actron.developer.inspector

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

class PrivateMcpReadBridgeTest {
    @Test
    fun failedListenerOpenRemovesPrivateDirectoryAndPreservesCause() {
        val folder = requireNotNull(Files.createTempDirectory("actron-mcp-open-failure-"))
        val cause = IOException("Synthetic listener open failure")
        try {
            val observed =
                assertFailsWith<IOException> {
                    PrivateMcpReadBridge(createFolder = { folder }, openListener = { throw cause }) {
                        error("Failed listener must not read snapshots")
                    }
                }
            assertSame(cause, observed)
            assertFalse(Files.exists(folder), "Listener creation failure must remove its private directory")
        } finally {
            Files.deleteIfExists(folder)
        }
    }

    @Test
    fun overLimitViewIsRefusedWithoutTerminatingTheReader() {
        val attempts = AtomicInteger()
        val valid = "{\"status\":\"closed\"}".encodeToByteArray()
        PrivateMcpReadBridge {
            if (attempts.getAndIncrement() == 0) ByteArray(64 * 1024 + 1) { 42 } else valid
        }.use { bridge ->
            assertContentEquals(ByteArray(0), read(bridge.path), "Oversized view must never be partially written")
            assertContentEquals(valid, read(bridge.path), "A refused view must not poison the next reader")
            assertEquals(2, attempts.get())
        }
    }

    @Test
    fun exactMaximumIsDeliveredInFull() {
        val maximum = ByteArray(64 * 1024) { (it % 127).toByte() }
        PrivateMcpReadBridge { maximum }.use { bridge ->
            assertContentEquals(maximum, read(bridge.path))
        }
    }

    private fun read(path: Path): ByteArray =
        requireNotNull(SocketChannel.open(StandardProtocolFamily.UNIX)).use { peer ->
            peer.connect(UnixDomainSocketAddress.of(path))
            val result =
                FutureTask<ByteArray> {
                    val output = ByteArrayOutputStream()
                    val buffer = requireNotNull(ByteBuffer.allocate(4096))
                    while (peer.read(buffer) >= 0) {
                        output.write(buffer.array(), 0, buffer.position())
                        buffer.clear()
                    }
                    requireNotNull(output.toByteArray())
                }
            Thread(result, "private-mcp-test-reader").start()
            requireNotNull(result.get(3, TimeUnit.SECONDS))
        }
}
