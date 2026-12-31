@file:OptIn(actron.core.InternalActronApi::class)

package actron.developer.action

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.InputKind
import actron.core.StoreProbe
import actron.core.StoreTrace
import actron.developer.inspector.MetadataGroupWire
import actron.developer.inspector.ProtectedConsumerSession
import actron.developer.inspector.StructuralInspectorRegistry
import actron.developer.inspector.loadSelectedReadIdentity
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.machine.AdmissionPolicy
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.statechart.machine.MachineStoreImpl
import actron.statechart.machine.MachineTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/** Independent synthetic owner process. Owner stdin is *not* a peer/SDK channel. */
object TransportActionWitness {
    private sealed interface Input : Action {
        data object Retry : Input

        data object Ignore : Input

        data object Fail : Input
    }

    private data object Never : Event

    private class Pause {
        private val armed = AtomicBoolean()
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun arm() {
            check(armed.compareAndSet(false, true))
        }

        fun waitEntered() {
            check(entered.await(5, TimeUnit.SECONDS)) { "synthetic callback not reached" }
        }

        fun release() {
            released.countDown()
        }

        fun pause() {
            if (armed.compareAndSet(true, false)) {
                entered.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                // Deliberately non-cooperative synthetic callback: disconnect must revoke before
                // interruption; an application decoder/clock may ignore interruption.
                while (released.count > 0) {
                    check(System.nanoTime() < deadline) { "synthetic pause timeout" }
                    try {
                        released.await(100, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        // Test cancellation before actual authority cut, not interrupt cooperation.
                    }
                }
            }
        }
    }

    private class Pauses {
        var clock = Pause()
        var decoder = Pause()
        var handoff = Pause()
        var send = Pause()
        var readPublish = Pause()

        fun reset() {
            clock.release()
            decoder.release()
            handoff.release()
            send.release()
            readPublish.release()
            clock = Pause()
            decoder = Pause()
            handoff = Pause()
            send = Pause()
            readPublish = Pause()
        }

        fun named(name: String): Pause =
            when (name) {
                "clock" -> clock
                "decoder" -> decoder
                "handoff" -> handoff
                "send" -> send
                "read-publish" -> readPublish
                else -> error("invalid local pause")
            }
    }

    private class Consumer(
        registry: StructuralInspectorRegistry,
        val instance: String,
        scope: CoroutineScope,
    ) {
        val pauses = Pauses()
        private val active = StateId("Active")
        private val machine =
            Machine<Int, Input, Nothing, Never>(
                DefinitionId("typed-action-transport"),
                DefinitionVersion("1"),
                StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
            ) {
                onAction(active, ActionMatcher.of<Input.Retry>("retry")) { context++ }
                onAction(active, ActionMatcher.of<Input.Fail>("fail")) { error("PRIVATE-FAILURE-SYNTHETIC") }
            }
        val store =
            registry.register(instance, machine) { observer ->
                MachineStore(
                    machine,
                    0,
                    CommandHandler<Nothing, Input> { _, _ -> },
                    scope,
                    object : MachineClock {
                        override fun now(): MachineTime {
                            pauses.clock.pause()
                            return MachineTime.Zero
                        }

                        override suspend fun delayUntil(deadline: MachineTime): Unit = awaitCancellation()
                    },
                    admission = AdmissionPolicy.Bounded(2),
                    observers = listOf(observer),
                ) {
                    exceptionHandler(ExceptionHandler.Ignore)
                    probe(
                        StoreProbe { trace ->
                            if (trace is StoreTrace.InputAccepted) {
                                val kind = trace.kind
                                if (kind is InputKind.Dispatch && (kind.action as? MachineInput.Dispatch<*>)?.action === Input.Retry) {
                                    pauses.handoff.pause()
                                }
                            }
                        },
                    )
                }
            }
        val impl = store as MachineStoreImpl<Int, Input, Nothing, Never>
        val binding =
            impl.bindDebugActions(
                instance,
                listOf(
                    DebugActionCodec("retry") { data ->
                        pauses.decoder.pause()
                        if (data.isEmpty()) DecodedAction.Accepted(Input.Retry) else DecodedAction.Invalid
                    },
                    DebugActionCodec("ignore") { data -> if (data.isEmpty()) DecodedAction.Accepted(Input.Ignore) else DecodedAction.Invalid },
                    DebugActionCodec("fail") { data -> if (data.isEmpty()) DecodedAction.Accepted(Input.Fail) else DecodedAction.Invalid },
                ),
                4,
            )
    }

    fun serve(args: Array<String>): Unit =
        runBlocking {
            require(args.size == 4)
            val identity = loadSelectedReadIdentity(File(args[0]), File(args[1]), File(args[2]))
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val registry = StructuralInspectorRegistry()
            val first = Consumer(registry, "switch/first", scope)
            val second = Consumer(registry, "switch/second", scope)
            first.impl.startAndAwait()
            second.impl.startAndAwait()
            val selection = registry.freeze(listOf(first.instance, second.instance))
            File(args[3]).writeText(MetadataGroupWire.vocabulary(selection.vocabulary()).toString())
            val bindings = mapOf(first.instance to TransportBinding(first.binding), second.instance to TransportBinding(second.binding))
            val ledger = OwnerActionLedger()
            var connectionId = 1
            var actions = ProtectedActionSession(bindings, connectionId, ledger, beforeWireWrite = { first.pauses.send.pause() }, beforeReadPublish = { first.pauses.readPublish.pause() })
            var session = ProtectedConsumerSession(identity.freshContext(), selection::grant, { token -> println("pending $token") }, actions = actions)
            println("ready ${session.port}")
            var grantTask: FutureTask<Boolean> = FutureTask(Callable<Boolean> { false })
            grantTask.run()
            try {
                while (true) {
                    val line =
                        try {
                            readln()
                        } catch (_: RuntimeException) {
                            break
                        }
                    val parts = line.split(' ')
                    when (parts.first()) {
                        "grant" -> {
                            println(if (session.grant(parts[1])) "granted" else "denied")
                        }

                        "grant-async" -> {
                            val selected = session
                            val token = parts[1]
                            grantTask = FutureTask(Callable<Boolean> { selected.grant(token) })
                            Thread(grantTask, "synthetic-owner-grant").start()
                            println("granting")
                        }

                        "grant-result" -> {
                            println(if (requireNotNull(grantTask.get(8, TimeUnit.SECONDS))) "granted" else "denied")
                        }

                        "deny" -> {
                            println(if (session.deny(parts[1])) "denied" else "stale")
                        }

                        "abort-cut" -> {
                            // Use the real binding and controller without a socket: selected send
                            // revocation must itself make the authority terminal, before I/O teardown.
                            val selected = ProtectedActionSession(bindings, 999, ledger)
                            selected.negotiated(4)
                            selected.readAttached(listOf(first.instance))
                            check(selected.ownerGrant(first.instance) == 1)
                            val demand = selected.prepare(2, DataInputStream(ByteArrayInputStream(byteArrayOf())))
                            check(selected.select(demand()).getValue("status").toString() == "\"granted\"")
                            check(selected.ownerRevokeWrite())
                            val regrant = selected.ownerGrant(first.instance)
                            selected.sent()
                            selected.close()
                            println(if (regrant == 0) "abort-cut" else "abort-cut-failed")
                        }

                        "write" -> {
                            println("write ${session.ownerGrantWrite(parts[1])}")
                        }

                        "revoke-write" -> {
                            session.ownerRevokeWrite()
                            println("revoked")
                        }

                        "revoke-read" -> {
                            session.revoke(parts[1])
                            println("revoked")
                        }

                        "grant-state" -> {
                            println(if (actions.ownerWriteActive()) "active" else "inactive")
                        }

                        "idle" -> {
                            check(first.impl.awaitIdle(5.seconds).isIdle && second.impl.awaitIdle(5.seconds).isIdle)
                            println("idle")
                        }

                        "state" -> {
                            println("state ${first.store.currentState.context} ${first.store.currentState.revision} ${second.store.currentState.context} ${second.store.currentState.revision}")
                        }

                        "arm" -> {
                            first.pauses.named(parts[1]).arm()
                            println("armed")
                        }

                        "entered" -> {
                            first.pauses.named(parts[1]).waitEntered()
                            println("entered")
                        }

                        "release" -> {
                            first.pauses.named(parts[1]).release()
                            println("released")
                        }

                        "freeze" -> {
                            first.impl.freeze()
                            println("frozen")
                        }

                        "freeze-second" -> {
                            second.impl.freeze()
                            println("frozen")
                        }

                        "abrupt-close-second" -> {
                            // Fault witness only: unexpectedly closed Store while its approved
                            // read attachment still exists. Normal teardown closes session first.
                            second.store.closeAndJoin()
                            println("store-closed")
                        }

                        "thaw" -> {
                            first.impl.thaw()
                            println("thawed")
                        }

                        "local" -> {
                            first.impl.dispatchAndAwait(Input.Retry)
                            println("local")
                        }

                        "audit" -> {
                            val records = actions.ownerRecords()
                            val values =
                                records.map { record ->
                                    val id = record.identity
                                    val terminal =
                                        if (record.ticket.isComplete) {
                                            when (val receipt = withTimeout(5_000) { record.ticket.await() }) {
                                                is MachineTerminalReceipt.Committed -> "committed:${receipt.input.value}:${receipt.revision}"
                                                is MachineTerminalReceipt.Ignored -> "ignored:${receipt.input.value}"
                                                is MachineTerminalReceipt.Failed -> "failed:${receipt.input.value}"
                                                is MachineTerminalReceipt.Discarded -> "discarded"
                                                is MachineTerminalReceipt.Unknown -> "unknown"
                                            }
                                        } else {
                                            "pending"
                                        }
                                    "${record.connectionId}:${id.generation}:${id.instance}:${id.sequence}:$terminal"
                                }
                            println("audit " + values.joinToString(","))
                        }

                        "session" -> {
                            first.pauses.reset()
                            session.close()
                            connectionId++
                            actions = ProtectedActionSession(bindings, connectionId, ledger, beforeWireWrite = { first.pauses.send.pause() }, beforeReadPublish = { first.pauses.readPublish.pause() })
                            session = ProtectedConsumerSession(identity.freshContext(), selection::grant, { token -> println("pending $token") }, actions = actions)
                            println("ready ${session.port}")
                        }

                        "close" -> {
                            session.close()
                            println("closed")
                        }

                        "teardown" -> {
                            // Required composition-root order: authority/transport terminal first,
                            // then registry and Stores; never rely on a later read poll.
                            session.close()
                            check(!actions.ownerWriteActive())
                            first.binding.close()
                            second.binding.close()
                            registry.close()
                            first.store.closeAndJoin()
                            second.store.closeAndJoin()
                            println("torn-down")
                        }

                        "quit" -> {
                            break
                        }

                        else -> {
                            error("unknown local fixture command")
                        }
                    }
                }
            } finally {
                first.pauses.reset()
                session.close()
                first.binding.close()
                second.binding.close()
                registry.close()
                first.store.closeAndJoin()
                second.store.closeAndJoin()
                scope.cancel()
            }
        }
}
