package actron.developer.inspector

import actron.developer.session.DisposableReadSessionIdentities
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ProtectedMetadataGroupReadStreamTest {
    @Test
    fun authenticatedMetadataDemandUsesRealStoresOnlyAfterLocalConsent() =
        DisposableReadSessionIdentities.withTemporaryIdentities { server, client, untrusted, _ ->
            runBlocking {
                val machine = consumerDefinition()
                val first = ConsumerMachine(machine, "switch/first", "PRIVATE-TLS-FIRST", this)
                val second = ConsumerMachine(machine, "switch/second", "PRIVATE-TLS-SECOND", this)
                val granted = CopyOnWriteArrayList<OwnerApprovedMetadataAttachment>()
                val grant = { grantGroup(first, second, granted) }
                try {
                    first.start()
                    second.start()
                    // No successful identity, no application decision or source construction.
                    connection(server, untrusted, { error("Untrusted peer requested consent") }, grant, reject = true) { peer ->
                        assertFailsWith<IOException> {
                            peer.startHandshake()
                            DataOutputStream(peer.outputStream).writeInt(METADATA_READ_VERSION)
                            DataInputStream(peer.inputStream).readUnsignedByte()
                        }
                    }
                    connection(server, client, { false }, grant) { peer ->
                        val input = DataInputStream(peer.inputStream)
                        DataOutputStream(peer.outputStream).writeInt(METADATA_READ_VERSION)
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(0, input.readUnsignedByte())
                        assertEquals(-1, input.read())
                    }
                    assertEquals(0, granted.size)
                    // An authenticated peer still cannot pipeline a read while the owner is undecided.
                    val waiting = CompletableFuture<Unit>()
                    val blocked = CompletableFuture<Boolean>()
                    connection(server, client, {
                        waiting.complete(Unit)
                        requireNotNull(blocked.get(5, TimeUnit.SECONDS))
                    }, grant, reject = true) { peer ->
                        val input = DataInputStream(peer.inputStream)
                        val output = DataOutputStream(peer.outputStream)
                        output.writeInt(METADATA_READ_VERSION)
                        assertEquals(1, input.readUnsignedByte())
                        waiting.get(2, TimeUnit.SECONDS)
                        output.writeByte(1)
                        assertEquals(-1, input.read())
                    }
                    assertEquals(0, granted.size)
                    val consent = CompletableFuture<Boolean>()
                    connection(server, client, { requireNotNull(consent.get(5, TimeUnit.SECONDS)) }, grant) { peer ->
                        val input = DataInputStream(peer.inputStream)
                        val output = DataOutputStream(peer.outputStream)
                        output.writeInt(METADATA_READ_VERSION)
                        assertEquals(1, input.readUnsignedByte())
                        peer.soTimeout = 200
                        assertFailsWith<SocketTimeoutException> { input.readUnsignedByte() }
                        assertEquals(0, granted.size)
                        peer.soTimeout = 5_000
                        consent.complete(true)
                        assertEquals(2, input.readUnsignedByte())
                        assertEquals(listOf("Off", "Off"), states(input, output))
                        // Real application commits progress while a peer is idle.
                        first.toggle()
                        second.toggle()
                        first.toggle()
                        assertEquals(listOf("Off", "On"), states(input, output))
                        granted[0].close()
                        assertEquals(listOf("On"), states(input, output))
                    }
                    assertEquals(InspectorMetadataRead.Closed, granted[1].read())
                    connection(server, client, { true }, grant) { peer ->
                        val input = DataInputStream(peer.inputStream)
                        val output = DataOutputStream(peer.outputStream)
                        output.writeInt(METADATA_READ_VERSION)
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(2, input.readUnsignedByte())
                        assertEquals(listOf("Off", "On"), states(input, output))
                    }
                    assertEquals(4, granted.size)
                    assertEquals(InspectorMetadataRead.Closed, granted[3].read())
                } finally {
                    first.store.closeAndJoin()
                    second.store.closeAndJoin()
                }
            }
        }

    @Test
    fun lengthIsCheckedBeforeReadingOrAllocatingTheMetadataBody() {
        val oversized = DataInputStream(ByteArrayInputStream(byteArrayOf(0, 1, 0, 1)))
        assertFailsWith<IllegalArgumentException> { ProtectedMetadataGroupReadStream.read(oversized) }
        val empty = DataInputStream(ByteArrayInputStream(byteArrayOf(0, 0, 0, 0)))
        assertFailsWith<IllegalArgumentException> { ProtectedMetadataGroupReadStream.read(empty) }
    }

    @Test
    fun stalledReaderReleasesItsAttachmentsWithoutPeerDisconnect() =
        DisposableReadSessionIdentities.withTemporaryIdentities { server, client, _, _ ->
            val nodes = (1..128).map { "node/$it/" + "x".repeat(112) }
            val released =
                java.util.concurrent.atomic
                    .AtomicInteger()
            val grant = {
                OwnerApprovedMetadataGroup(
                    (1..3).map { index ->
                        val definition = InspectorMetadataDefinition("machine/$index", "def", "1", nodes.toSet(), 0)
                        var first = true
                        OwnerApprovedMetadataAttachment(definition, poll = {
                            if (first) {
                                first = false
                                InspectorMetadataPoll.Ready(InspectorMetadataFrame(1, nodes, emptyList()))
                            } else {
                                InspectorMetadataPoll.Drained(1)
                            }
                        }, release = { released.incrementAndGet() })
                    },
                )
            }
            val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            (server.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket).use { listener ->
                listener.needClientAuth = true
                listener.enabledProtocols = arrayOf("TLSv1.3")
                listener.soTimeout = 5_000
                val worker =
                    FutureTask<Unit> {
                        val socket = listener.accept() as SSLSocket
                        socket.sendBufferSize = 1024
                        assertFailsWith<IOException> { ProtectedMetadataGroupReadStream.serve(socket, { true }) { MetadataOwnerGrant.Granted(grant()) } }
                    }
                Thread(worker).start()
                try {
                    (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use { peer ->
                        peer.receiveBufferSize = 1024
                        peer.enabledProtocols = arrayOf("TLSv1.3")
                        peer.soTimeout = 5_000
                        val input = DataInputStream(peer.inputStream)
                        val output = DataOutputStream(peer.outputStream)
                        output.writeInt(METADATA_READ_VERSION)
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(2, input.readUnsignedByte())
                        // More than 10 MiB of bounded responses would be required. Do not read.
                        output.write(ByteArray(256) { 1 })
                        output.flush()
                        worker.get(12, TimeUnit.SECONDS)
                        assertEquals(3, released.get())
                    }
                } finally {
                    listener.close()
                    worker.get(10, TimeUnit.SECONDS)
                }
            }
        }

    private fun grantGroup(
        first: ConsumerMachine,
        second: ConsumerMachine,
        granted: MutableList<OwnerApprovedMetadataAttachment>,
    ): OwnerApprovedMetadataGroup {
        val acquired = mutableListOf<OwnerApprovedMetadataAttachment>()
        try {
            acquired += first.grant()
            acquired += second.grant()
            val group = OwnerApprovedMetadataGroup(acquired)
            granted.addAll(acquired)
            return group
        } catch (failure: Throwable) {
            acquired.forEach { it.close() }
            throw failure
        }
    }

    private fun states(
        input: DataInputStream,
        output: DataOutputStream,
    ): List<String> {
        output.writeByte(1)
        val text = ProtectedMetadataGroupReadStream.read(input).decodeToString()
        assertFalse(text.contains("PRIVATE-TLS"))
        val machines =
            Json
                .parseToJsonElement(text)
                .jsonObject
                .getValue("machines")
                .jsonArray
        return machines.map { machine ->
            machine.jsonObject
                .getValue("frames")
                .jsonArray
                .last()
                .jsonObject
                .getValue("active")
                .jsonArray
                .single()
                .jsonPrimitive.content
        }
    }

    private inline fun connection(
        server: SSLContext,
        client: SSLContext,
        noinline approve: (MetadataReadRequest) -> Boolean,
        noinline grant: () -> OwnerApprovedMetadataGroup,
        reject: Boolean = false,
        exercise: (SSLSocket) -> Unit,
    ) {
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        (server.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket).use { listener ->
            listener.needClientAuth = true
            listener.enabledProtocols = arrayOf("TLSv1.3")
            listener.soTimeout = 5_000
            val worker =
                FutureTask<Unit> {
                    val socket = listener.accept() as SSLSocket
                    if (reject) {
                        assertFailsWith<IOException> { ProtectedMetadataGroupReadStream.serve(socket, approve) { MetadataOwnerGrant.Granted(grant()) } }
                    } else {
                        ProtectedMetadataGroupReadStream.serve(socket, approve) { MetadataOwnerGrant.Granted(grant()) }
                    }
                }
            Thread(worker).start()
            try {
                (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use { peer ->
                    peer.enabledProtocols = arrayOf("TLSv1.3")
                    peer.soTimeout = 5_000
                    exercise(peer)
                }
            } finally {
                listener.close()
                worker.get(10, TimeUnit.SECONDS)
            }
        }
    }
}
