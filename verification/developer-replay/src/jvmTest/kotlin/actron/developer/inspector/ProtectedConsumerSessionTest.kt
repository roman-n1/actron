package actron.developer.inspector

import actron.developer.session.DisposableReadSessionIdentities
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class ProtectedConsumerSessionTest {
    @Test
    fun appOwnerAndAllStoresSharingOneDispatcherReachReadinessAndRunCommand() =
        runBlocking {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { owner ->
                withContext(owner) {
                    val application = RegisteredConsumerApplication(this, "PRIVATE-SINGLE-OWNER")
                    try {
                        withTimeout(5_000) {
                            val selection = application.start()
                            selection.grant().use { group ->
                                assertEquals(listOf(CONSUMER_FIRST, CONSUMER_SECOND, CONSUMER_WORK), group.discover().map { it.instance })
                                application.toggleFirst()
                                application.startWork()
                                application.finishWork()
                                assertEquals(
                                    "Done",
                                    application.work.state.value.configuration.active
                                        .single()
                                        .value,
                                )
                            }
                        }
                    } finally {
                        application.closeAndJoin()
                    }
                }
            }
        }

    @Test
    fun revokeWhileAcquiringBothRealStoresDeniesInsteadOfFailingClose() = exerciseRevokedGrant(Stop.Revoke)

    @Test
    fun grantReadinessTimeoutRevokesAndClosesBeforeDelayedAttachmentCanPublish() = exerciseRevokedGrant(Stop.Timeout)

    @Test
    fun concurrentCloseEndsTransportAndWaitsForLateAcquisitionCleanup() = exerciseRevokedGrant(Stop.Close)

    @Test
    fun interruptedOwnerWaitRevokesAndRestoresInterruptFlag() = exerciseRevokedGrant(Stop.Interrupt)

    @Test
    fun unexpectedOwnerAcquisitionFailureRemainsExceptionalAndReleasesGroup() =
        runBlocking {
            val (server, client) = DisposableReadSessionIdentities.localPair()
            val application = RegisteredConsumerApplication(this, "PRIVATE-RACE")
            val token = CompletableFuture<String>()
            val failure = IllegalStateException("synthetic application acquisition failure")
            try {
                val selection = application.start()
                val session =
                    ProtectedConsumerSession(server, {
                        // A provider that fails before handing off the group still owns its rollback.
                        selection.grant().use { throw failure }
                    }, onPending = { token.complete(it) })
                try {
                    connect(client, session.port).use { peer ->
                        val input = request(peer)
                        val exactToken = requireNotNull(token.get(5, TimeUnit.SECONDS))
                        assertSame(failure, assertFailsWith<ExecutionException> { session.grant(exactToken) }.cause)
                        assertAborted(input)
                    }
                    assertSame(failure, assertFailsWith<ExecutionException> { session.close() }.cause)
                    selection.grant().use { assertEquals(3, it.snapshot().size) }
                } finally {
                    runCatching { session.close() }
                }
            } finally {
                application.closeAndJoin()
            }
        }

    private enum class Stop { Revoke, Timeout, Close, Interrupt }

    private fun exerciseRevokedGrant(stop: Stop) =
        runBlocking {
            val (server, client) = DisposableReadSessionIdentities.localPair()
            val application = RegisteredConsumerApplication(this, "PRIVATE-RACE")
            val token = CompletableFuture<String>()
            val finished = CompletableFuture<Unit>()
            try {
                val selection = application.start()
                val paused = PausedAcquisition(selection::grant)
                ProtectedConsumerSession(
                    server,
                    paused::acquire,
                    onPending = { token.complete(it) },
                    onFinished = { finished.complete(Unit) },
                ).use { session ->
                    val port = session.port
                    try {
                        connect(client, port).use { peer ->
                            val input = request(peer)
                            val exactToken = requireNotNull(token.get(5, TimeUnit.SECONDS))
                            val grant = LocalGrant(session, exactToken)
                            paused.awaitAcquired()
                            stopGrant(stop, session, grant, input, paused)
                        }
                        finished.get(10, TimeUnit.SECONDS)
                        // The single-connection listener has terminated independently of explicit cleanup.
                        assertFailsWith<ConnectException> {
                            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1_000) }
                        }
                        session.revoke(CONSUMER_FIRST) // disconnected local UI may still show the old controls
                        session.close()
                        // A fresh group grant proves all three real attachments were released.
                        selection.grant().use { assertEquals(3, it.snapshot().size) }
                    } finally {
                        paused.release()
                    }
                }
            } finally {
                application.closeAndJoin()
            }
        }

    private fun stopGrant(
        stop: Stop,
        session: ProtectedConsumerSession,
        grant: LocalGrant,
        input: DataInputStream,
        paused: PausedAcquisition,
    ) {
        when (stop) {
            Stop.Timeout -> {
                assertFalse(grant.await(8).accepted, "owner readiness timeout must be a denial")
                assertAborted(input)
                paused.release()
            }

            Stop.Revoke -> {
                session.revokeAll()
                assertFalse(grant.await(2).accepted, "owner revocation must be a denial before acquisition returns")
                paused.release()
                assertEquals(0, input.readUnsignedByte(), "revocation before publication must deny")
                assertEquals(-1, input.read(), "no observation after denial")
            }

            Stop.Close -> {
                val closing = FutureTask<Unit> { session.close() }
                Thread(closing, "actron-test-local-close").start()
                assertFalse(grant.await(2).accepted, "owner close must deny before acquisition returns")
                assertAborted(input)
                paused.release()
                closing.get(10, TimeUnit.SECONDS)
            }

            Stop.Interrupt -> {
                grant.interrupt()
                val cancelled = grant.await(2)
                assertFalse(cancelled.accepted, "interrupted owner wait must deny")
                assertTrue(cancelled.interrupted, "interrupted owner wait must restore interrupt status")
                assertAborted(input)
                paused.release()
            }
        }
    }

    private data class LocalDecision(
        val accepted: Boolean,
        val interrupted: Boolean,
    )

    private class LocalGrant(
        session: ProtectedConsumerSession,
        token: String,
    ) {
        private val decision: FutureTask<LocalDecision> =
            FutureTask {
                val accepted = session.grant(token)
                LocalDecision(accepted, Thread.currentThread().isInterrupted)
            }
        private val owner = Thread(decision, "actron-test-local-grant").apply { start() }

        fun await(seconds: Long): LocalDecision =
            try {
                requireNotNull(decision.get(seconds, TimeUnit.SECONDS))
            } catch (_: TimeoutException) {
                fail("Local readiness did not reach a terminal result within the owner wait bound")
            }

        fun interrupt() = owner.interrupt()
    }

    private class PausedAcquisition(
        private val obtain: () -> OwnerApprovedMetadataGroup,
    ) {
        private val acquired = CountDownLatch(1)
        private val resume = CountDownLatch(1)

        fun acquire(): OwnerApprovedMetadataGroup {
            val attachment = obtain()
            try {
                acquired.countDown()
                check(resume.await(15, TimeUnit.SECONDS))
                return attachment
            } catch (failure: Throwable) {
                attachment.close()
                throw failure
            }
        }

        fun awaitAcquired() = assertTrue(acquired.await(5, TimeUnit.SECONDS), "all real stores acquired before revocation")

        fun release() = resume.countDown()
    }

    private fun connect(
        client: SSLContext,
        port: Int,
    ): SSLSocket {
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        return (client.socketFactory.createSocket(loopback, port) as SSLSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
            soTimeout = 8_000
        }
    }

    private fun request(peer: SSLSocket): DataInputStream {
        val input = DataInputStream(peer.inputStream)
        DataOutputStream(peer.outputStream).writeInt(METADATA_READ_VERSION)
        assertEquals(1, input.readUnsignedByte(), "local consent pending")
        return input
    }

    private fun assertAborted(input: DataInputStream) {
        try {
            assertEquals(-1, input.read(), "ended grant must close without an attachment")
        } catch (_: SocketTimeoutException) {
            fail("Ended grant left the connection open")
        } catch (_: IOException) {
            // Abortive close is also a terminal connection outcome, never an observation.
        }
    }
}
