@file:OptIn(actron.core.InternalActronApi::class)

package actron.developer.action

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.InputAttribution
import actron.core.InputId
import actron.core.InputKind
import actron.core.Plugin
import actron.core.PluginExecutionPolicy
import actron.core.StoreProbe
import actron.core.StoreTrace
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.machine.AdmissionPolicy
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.statechart.machine.MachineStoreImpl
import actron.statechart.machine.MachineTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Packaged, real Store synthetic local witness; no network, listener or application data. */
object AtomicActionWitness {
    private sealed interface Input : Action {
        data object Retry : Input

        data object Ignore : Input

        data object Fail : Input
    }

    private data object Never : Event

    private class Switch {
        private val armed = AtomicBoolean()
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun arm() {
            check(armed.compareAndSet(false, true))
        }

        fun pause() {
            if (armed.compareAndSet(true, false)) {
                entered.countDown()
                check(released.await(10, TimeUnit.SECONDS)) { "gate timeout" }
            }
        }

        fun waitUntilEntered() {
            check(entered.await(5, TimeUnit.SECONDS)) { "no callback entry" }
        }

        fun release() = released.countDown()
    }

    private class Clock(
        private val gate: Switch,
    ) : MachineClock {
        override fun now(): MachineTime {
            gate.pause()
            return MachineTime.Zero
        }

        override suspend fun delayUntil(deadline: MachineTime) = awaitCancellation()
    }

    private class Fixture(
        maxOutstanding: Int = 4,
        onState: suspend (Int) -> Unit = {},
        onRetryAcceptance: (InputId) -> Unit = {},
        exceptionPolicy: ExceptionHandler = ExceptionHandler.Ignore,
        onStartupAcceptance: () -> Unit = {},
        onStoreClosed: () -> Unit = {},
    ) {
        val clock = Switch()
        val decoder = Switch()
        val decoded = AtomicInteger()
        private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        private val active = StateId("active")
        private val machine =
            Machine<Int, Input, Nothing, Never>(
                DefinitionId("debug-only-action-witness"),
                DefinitionVersion("1"),
                StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
            ) {
                onAction(active, ActionMatcher.of<Input.Retry>("retry")) { context++ }
                onAction(active, ActionMatcher.of<Input.Fail>("fail")) { error("synthetic failure; not exposed") }
            }
        val store =
            MachineStore(
                machine,
                0,
                CommandHandler<Nothing, Input> { _, _ -> },
                scope,
                Clock(clock),
                admission = AdmissionPolicy.Bounded(2),
            ) {
                exceptionHandler(exceptionPolicy)
                pluginExecutionPolicy(PluginExecutionPolicy.InRegistrationOrder)
                probe(
                    StoreProbe { trace ->
                        if (trace is StoreTrace.InputAccepted) {
                            val kind = trace.kind
                            if (kind === InputKind.Startup) onStartupAcceptance()
                            if (kind is InputKind.Dispatch && (kind.action as? MachineInput.Dispatch<*>)?.action === Input.Retry) {
                                onRetryAcceptance(trace.input)
                            }
                        }
                        if (trace === StoreTrace.StoreClosed) onStoreClosed()
                    },
                )
                plugin(Plugin(onState = { _, snapshot -> onState(snapshot.context) }))
            }
        val impl = store as MachineStoreImpl<Int, Input, Nothing, Never>
        val binding =
            impl.bindDebugActions(
                "one",
                listOf(
                    DebugActionCodec("retry") { payload ->
                        decoded.incrementAndGet()
                        decoder.pause()
                        if (payload.isEmpty()) DecodedAction.Accepted(Input.Retry) else DecodedAction.Invalid
                    },
                    DebugActionCodec("ignore") { DecodedAction.Accepted(Input.Ignore) },
                    DebugActionCodec("fail") { DecodedAction.Accepted(Input.Fail) },
                    DebugActionCodec("throw") { error("synthetic decoder failure; not exposed") },
                ),
                maxOutstanding,
            )

        suspend fun start() = impl.startAndAwait()

        fun offer(
            grant: DebugWriteGrant,
            sequence: Int,
            id: String = "retry",
            instance: String = "one",
            payload: ByteArray = byteArrayOf(),
        ): ReceiptAdmission = binding.offer(grant, instance, sequence, id, payload)

        suspend fun cleanup() {
            clock.release()
            decoder.release()
            binding.close()
            store.closeAndJoin()
            scope.cancel()
        }
    }

    private fun accepted(admission: ReceiptAdmission): MachineReceiptTicket {
        check(admission is ReceiptAdmission.Accepted) { "Expected accepted, got ${admission::class.simpleName}" }
        return admission.ticket
    }

    private suspend fun MachineReceiptTicket.terminal(): MachineTerminalReceipt = withTimeout(5_000) { await() }

    private suspend fun admissionAndReceipts() {
        val f = Fixture()
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            check(f.offer(DebugWriteGrant(), 1) === ReceiptAdmission.Denied)
            check(f.offer(grant, 1, instance = "wrong") === ReceiptAdmission.Denied) { "wrong instance admitted" }
            check(f.offer(grant, 2) === ReceiptAdmission.Denied) { "out-of-order request admitted" }
            check(f.decoded.get() == 0)
            check(f.offer(grant, 1, id = "unknown") === ReceiptAdmission.Invalid)
            check(f.offer(grant, 1, payload = ByteArray(4097)) === ReceiptAdmission.Invalid)
            check(f.offer(grant, 1, payload = byteArrayOf(1)) === ReceiptAdmission.Invalid)
            check(f.offer(grant, 1, id = "throw") === ReceiptAdmission.PreparationFailed)
            f.impl.freeze()
            val one = accepted(f.offer(grant, 1))
            check(f.offer(grant, 1) === ReceiptAdmission.Denied)
            val two = accepted(f.offer(grant, 2))
            check(f.offer(grant, 3) == ReceiptAdmission.Rejected(2, 2))
            check(f.offer(grant, 3) === ReceiptAdmission.Denied)
            check(f.binding.ownerRevoke(grant))
            check(f.offer(grant, 4) === ReceiptAdmission.Denied)
            check(f.impl.pendingAdmissions == 2 && f.store.currentState.context == 0)
            f.impl.thaw()
            val first = one.terminal()
            val second = two.terminal()
            check(first is MachineTerminalReceipt.Committed && second is MachineTerminalReceipt.Committed)
            check(first.input != second.input && first.revision == 2L && second.revision == 3L)
            check(first.processing == ReceiptProcessing.Completed && second.processing == ReceiptProcessing.Completed)
            check(f.store.currentState.context == 2)
            val fresh = f.binding.ownerGrant()
            check(f.offer(grant, 4) === ReceiptAdmission.Denied)
            val ignored = accepted(f.offer(fresh, 1, "ignore")).terminal()
            val failed = accepted(f.offer(fresh, 2, "fail")).terminal()
            check(ignored is MachineTerminalReceipt.Ignored && ignored.reason == IgnoreReason.NoTransition)
            check(failed is MachineTerminalReceipt.Failed && failed.processing == ReceiptProcessing.Failed)
            check(f.store.currentState.context == 2)
            // Old request IDs remain denied after terminal ring eviction; a fresh local grant is distinct.
            for (sequence in 3..22) {
                check(accepted(f.offer(fresh, sequence)).terminal() is MachineTerminalReceipt.Committed)
            }
            check(f.binding.ownerTickets().size <= 16)
            check(f.offer(fresh, 1) === ReceiptAdmission.Denied)
            check(f.store.currentState.context == 22)
            println("P2_ADMISSION_RECEIPTS:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun revokeDuringPreparation(useClock: Boolean) {
        val f = Fixture()
        val executor = checkNotNull(Executors.newFixedThreadPool(2))
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            val callback = if (useClock) f.clock else f.decoder
            callback.arm()
            val offer: Future<ReceiptAdmission> = checkNotNull(executor.submit<ReceiptAdmission> { f.offer(grant, 1) })
            callback.waitUntilEntered()
            check(f.impl.pendingAdmissions == 0)
            val revocation: Future<Boolean> = checkNotNull(executor.submit<Boolean> { f.binding.ownerRevoke(grant) })
            check(requireNotNull(revocation.get(2, TimeUnit.SECONDS))) { "revocation blocked by preparation" }
            callback.release()
            check(offer.get(5, TimeUnit.SECONDS) === ReceiptAdmission.Denied) { "stale grant admitted after revocation" }
            check(f.impl.pendingAdmissions == 0 && f.store.currentState.context == 0)
            println(if (useClock) "P2_REVOKE_CLOCK:OK" else "P2_REVOKE_DECODER:OK")
        } finally {
            f.cleanup()
            executor.shutdownNow()
        }
    }

    private suspend fun concurrentReplay() {
        val f = Fixture()
        val executor = checkNotNull(Executors.newSingleThreadExecutor())
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            f.decoder.arm()
            val earlier: Future<ReceiptAdmission> = checkNotNull(executor.submit<ReceiptAdmission> { f.offer(grant, 1) })
            f.decoder.waitUntilEntered()
            val winner = accepted(f.offer(grant, 1))
            f.decoder.release()
            check(earlier.get(5, TimeUnit.SECONDS) === ReceiptAdmission.Denied) { "concurrent duplicate admitted" }
            check(winner.terminal() is MachineTerminalReceipt.Committed && f.store.currentState.context == 1)
            println("P2_CONCURRENT_REPLAY:OK")
        } finally {
            f.cleanup()
            executor.shutdownNow()
        }
    }

    private suspend fun revokeDuringHandoff() {
        val handoff = Switch()
        val f = Fixture(onRetryAcceptance = { handoff.pause() })
        val executor = checkNotNull(Executors.newFixedThreadPool(2))
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            handoff.arm()
            val offer: Future<ReceiptAdmission> = checkNotNull(executor.submit<ReceiptAdmission> { f.offer(grant, 1) })
            handoff.waitUntilEntered()
            val revoke: Future<Boolean> = checkNotNull(executor.submit<Boolean> { f.binding.ownerRevoke(grant) })
            check(requireNotNull(revoke.get(2, TimeUnit.SECONDS))) { "revocation blocked by Store callback" }
            handoff.release()
            val accepted = accepted(checkNotNull(offer.get(5, TimeUnit.SECONDS)))
            check(accepted.terminal() is MachineTerminalReceipt.Committed && f.store.currentState.context == 1)
            check(f.offer(grant, 2) === ReceiptAdmission.Denied)
            println("P2_REVOKE_HANDOFF:OK")
        } finally {
            handoff.release()
            f.cleanup()
            executor.shutdownNow()
        }
    }

    private suspend fun boundedOutstanding() {
        val f = Fixture(maxOutstanding = 1)
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            f.impl.freeze()
            val one = accepted(f.offer(grant, 1))
            check(f.offer(grant, 2) === ReceiptAdmission.OutstandingLimit)
            check(f.impl.pendingAdmissions == 1)
            check(f.offer(grant, 2) === ReceiptAdmission.Denied)
            f.impl.thaw()
            check(one.terminal() is MachineTerminalReceipt.Committed)
            check(accepted(f.offer(grant, 3)).terminal() is MachineTerminalReceipt.Committed)
            println("P2_OUTSTANDING_BOUND:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun preHandoffClose() {
        val f = Fixture()
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            f.impl.freeze()
            val accepted = accepted(f.offer(grant, 1))
            f.store.closeAndJoin()
            check(accepted.terminal() == MachineTerminalReceipt.Discarded(InputAttribution.Unattributed, ReceiptDiscard.BeforeHandoff))
            check(f.offer(grant, 2) === ReceiptAdmission.Closed)
            check(f.store.currentState.context == 0)
            println("P2_PRE_HANDOFF_CLOSE:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun committedBeforePublication() {
        val entered = CompletableDeferred<Unit>()
        val f =
            Fixture(onState = { count ->
                if (count == 1) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            })
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            val one = accepted(f.offer(grant, 1))
            withTimeout(5_000) { entered.await() }
            check(f.store.currentState.context == 1)
            f.store.closeAndJoin()
            val result = one.terminal()
            check(result is MachineTerminalReceipt.Committed && result.revision == 2L && result.processing == ReceiptProcessing.Cancelled) { "committed cancellation relabeled" }
            println("P2_COMMITTED_CANCELLED:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun cancelWaiter() {
        val f = Fixture()
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            f.impl.freeze()
            val one = accepted(f.offer(grant, 1))
            kotlinx.coroutines.coroutineScope {
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { one.await() }
                check(!waiter.isCompleted)
                waiter.cancelAndJoin()
            }
            f.impl.thaw()
            check(one.terminal() is MachineTerminalReceipt.Committed && f.store.currentState.context == 1)
            println("P2_CANCEL_WAITER:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun closeDuringAcceptance() {
        var close: () -> Unit = {}
        val f = Fixture(onRetryAcceptance = { close() })
        close = f.store::close
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            val one = accepted(f.offer(grant, 1))
            f.store.closeAndJoin()
            val result = one.terminal()
            check(result is MachineTerminalReceipt.Discarded && result.attribution != InputAttribution.Unattributed && result.reason == ReceiptDiscard.StoreClosed)
            check(f.store.currentState.context == 0)
            println("P2_CLOSE_DURING_ACCEPTANCE:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun rethrowingAcceptanceProbe() {
        val attribution = CompletableDeferred<InputId>()
        val f =
            Fixture(
                onRetryAcceptance = { input ->
                    attribution.complete(input)
                    error("synthetic application acceptance failure")
                },
                exceptionPolicy = ExceptionHandler.Rethrow,
            )
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            val outcome =
                try {
                    f.offer(grant, 1)
                } catch (_: Exception) {
                    error("accepted receipt escaped as raw application exception")
                }
            val ticket = accepted(outcome)
            val actual = withTimeout(5_000) { attribution.await() }
            val terminal = ticket.terminal()
            check(terminal == MachineTerminalReceipt.Unknown(actual, ReceiptProcessing.Failed)) { "lost attributed acceptance failure" }
            check(f.binding.ownerTickets().single() === ticket)
            check(f.store.currentState.context == 0)
            check(f.impl.pendingAdmissions == 0)
            println("P2_ACCEPTANCE_PROBE_FAILURE:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun rethrowingStartupAcceptanceProbe() {
        val startup = AtomicBoolean()
        val f =
            Fixture(
                onStartupAcceptance = {
                    startup.set(true)
                    error("synthetic startup acceptance failure")
                },
                onRetryAcceptance = { error("dispatch acceptance after startup failure") },
                exceptionPolicy = ExceptionHandler.Rethrow,
            )
        try {
            val grant = f.binding.ownerGrant()
            val ticket = accepted(f.offer(grant, 1))
            check(startup.get()) { "startup acceptance probe did not run" }
            check(ticket.terminal() == MachineTerminalReceipt.Unknown(InputAttribution.Unattributed, ReceiptProcessing.Failed)) { "fabricated dispatch attribution" }
            check(f.binding.ownerTickets().single() === ticket)
            check(f.store.currentState.context == 0 && f.impl.pendingAdmissions == 0)
            println("P2_STARTUP_PROBE_FAILURE:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun fatalHandoffFailure() {
        val original = AssertionError("synthetic fatal handoff")
        val closed = CompletableDeferred<Unit>()
        val f =
            Fixture(
                onRetryAcceptance = { throw original },
                exceptionPolicy = ExceptionHandler.Rethrow,
                onStoreClosed = {
                    closed.complete(Unit)
                    error("synthetic cleanup probe failure")
                },
            )
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            val propagated =
                try {
                    f.offer(grant, 1)
                    false
                } catch (failure: Throwable) {
                    failure === original
                }
            check(propagated) { "fatal handoff masked by cleanup" }
            withTimeout(5_000) { closed.await() }
            check(
                f.binding
                    .ownerTickets()
                    .single()
                    .terminal() is MachineTerminalReceipt.Unknown,
            )
            check(f.store.currentState.context == 0 && f.impl.pendingAdmissions == 0)
            println("P2_FATAL_HANDOFF:OK")
        } finally {
            f.cleanup()
        }
    }

    private suspend fun interleavedLocalDispatch() {
        // InputAccepted executes synchronously on the test's thaw caller.
        val observed = mutableListOf<InputId>()
        val done = CompletableDeferred<Unit>()
        val f =
            Fixture(
                onState = { if (it == 4) done.complete(Unit) },
                onRetryAcceptance = { observed.add(it) },
            )
        try {
            f.start()
            val grant = f.binding.ownerGrant()
            // The identical singleton is used on both paths; only the real submission owns a ticket.
            f.impl.freeze()
            f.store.dispatch(Input.Retry)
            val first = accepted(f.offer(grant, 1))
            check(f.impl.pendingAdmissions == 2 && observed.isEmpty())
            f.impl.thaw()
            val a = first.terminal()
            check(a is MachineTerminalReceipt.Committed && a.revision == 3L && a.input == observed.toList()[1]) { "ordinary input stole receipt" }
            f.impl.freeze()
            val second = accepted(f.offer(grant, 2))
            f.store.dispatch(Input.Retry)
            f.impl.thaw()
            val b = second.terminal()
            withTimeout(5_000) { done.await() }
            f.store.closeAndJoin()
            val ids = observed.toList()
            check(ids.size == 4 && ids.distinct().size == 4 && b is MachineTerminalReceipt.Committed && b.input == ids[2] && b.revision == 4L) { "ordinary input stole receipt" }
            check(f.store.currentState.context == 4)
            check(f.binding.ownerTickets() == listOf(first, second))
            println("P2_INTERLEAVED_LOCAL:OK")
        } finally {
            f.cleanup()
        }
    }

    fun verify() =
        runBlocking {
            admissionAndReceipts()
            revokeDuringPreparation(useClock = true)
            revokeDuringPreparation(useClock = false)
            concurrentReplay()
            revokeDuringHandoff()
            boundedOutstanding()
            preHandoffClose()
            committedBeforePublication()
            cancelWaiter()
            closeDuringAcceptance()
            rethrowingAcceptanceProbe()
            interleavedLocalDispatch()
            rethrowingStartupAcceptanceProbe()
            fatalHandoffFailure()
            println("P2_ATOMIC_LOCAL_WITNESS:14")
        }
}
