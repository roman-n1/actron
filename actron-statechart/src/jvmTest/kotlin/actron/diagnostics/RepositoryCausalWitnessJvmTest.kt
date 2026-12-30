package actron.diagnostics

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.observability.StoreInstanceId
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.CommandId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineStore
import actron.statechart.machine.ResultSink
import actron.test.awaitIdle
import actron.test.dispatchAndAwait
import actron.test.startAndAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Application-owned synthetic witness: no SDK, global context, production listener or new API. */
class RepositoryCausalWitnessJvmTest {
    @Test
    fun twoRealStoresCorrelateTheSameRepositoryAcrossDispatchers() =
        runRepositoryWitness {
            exerciseSharedRepository(it)
        }

    @Test
    fun delayedRepositoryResultDoesNotInventEvictedAncestor() =
        runRepositoryWitness {
            val observations = Channel<CausalTraceEvent>(16)
            val hub = CausalTraceHub(capacity = 2, sink = DiagnosticSink { observations.trySend(it).getOrThrow() })
            val repository = SharedRepository(it)
            val store = newStore(machine(), StoreInstanceId("eviction"), hub, repository)
            try {
                store.startAndAwait()
                store.dispatchAndAwait(Input.Load(Request.Success))
                val started = repository.receipts.receive()
                val original = registration(hub, started.key)
                repeat(3) { store.dispatchAndAwait(Input.Ping) }
                assertEquals(2, hub.snapshot().size)
                assertTrue(hub.snapshot().none { it.origin == original.origin })
                repository.releaseSuccess.complete(Unit)
                assertEquals(started.copy(stage = Stage.Succeeded), repository.receipts.receive())
                val accepted = observations.awaitResult(started.key)
                store.awaitIdle()
                assertEquals("handled", accepted.outcome)
                assertEquals(original.origin, accepted.parent)
                assertEquals(original.trace, accepted.trace)
                assertTrue(accepted.incomplete)
                assertEquals(setOf(StateId("Success")), store.currentState.configuration.active)
            } finally {
                store.closeAndJoin()
            }
        }

    private fun runRepositoryWitness(block: suspend CoroutineScope.(CoroutineDispatcher) -> Unit) =
        runBlocking {
            withTimeout(15_000) {
                checkNotNull(Executors.newSingleThreadExecutor())
                    .asCoroutineDispatcher()
                    .use { dispatcher -> block(dispatcher) }
            }
        }

    private suspend fun CoroutineScope.exerciseSharedRepository(dispatcher: CoroutineDispatcher) {
        val firstId = StoreInstanceId("first")
        val secondId = StoreInstanceId("second")
        val repositoryThread = withContext(dispatcher) { checkNotNull(Thread.currentThread()).id }
        val observations = Channel<CausalTraceEvent>(32)
        val hub = CausalTraceHub(capacity = 32, sink = DiagnosticSink { observations.trySend(it).getOrThrow() })
        val repository = SharedRepository(dispatcher)
        val definition = machine()
        val first = newStore(definition, firstId, hub, repository)
        val second = newStore(definition, secondId, hub, repository)
        try {
            first.startAndAwait()
            second.startAndAwait()
            first.dispatchAndAwait(Input.Load(Request.Delayed))
            val firstStarted = repository.receipts.receive()
            assertEquals(Stage.Started, firstStarted.stage)
            second.dispatchAndAwait(Input.Load(Request.Success))
            val secondStarted = repository.receipts.receive()
            assertEquals(Stage.Started, secondStarted.stage)
            assertEquals(firstStarted.key.command, secondStarted.key.command, "Command IDs are local to a Store")
            assertNotEquals(firstStarted.key, secondStarted.key)
            val firstRoot = registration(hub, firstStarted.key)
            val secondRoot = registration(hub, secondStarted.key)
            assertNotEquals(firstRoot.trace, secondRoot.trace)
            assertEquals(firstId, firstRoot.origin.store)
            assertEquals(secondId, secondRoot.origin.store)

            first.dispatchAndAwait(Input.Cancel)
            assertEquals(firstStarted.copy(stage = Stage.Cancelled), repository.receipts.receive())
            // Deliberately simulate a late callback outside the cancelled command body.
            // An ordinary handler must never publish a result from cancellation cleanup.
            repository.lateSink.await().result(Input.Found("PRIVATE-LATE-RESPONSE"))
            val stale = observations.awaitResult(firstStarted.key)
            first.awaitIdle()
            assertEquals("ignored:StaleCommand", stale.outcome)
            assertEquals(firstRoot.origin, stale.parent)
            assertEquals(firstRoot.trace, stale.trace)
            assertEquals(setOf(StateId("Idle")), first.currentState.configuration.active)

            repository.releaseSuccess.complete(Unit)
            assertEquals(secondStarted.copy(stage = Stage.Succeeded), repository.receipts.receive())
            val accepted = observations.awaitResult(secondStarted.key)
            second.awaitIdle()
            assertEquals("handled", accepted.outcome)
            assertEquals(secondRoot.origin, accepted.parent)
            assertEquals(secondRoot.trace, accepted.trace)
            assertEquals(setOf(StateId("Success")), second.currentState.configuration.active)

            first.dispatchAndAwait(Input.Load(Request.Failure))
            val failedStart = repository.receipts.receive()
            assertEquals(Stage.Started, failedStart.stage)
            assertEquals(firstId, failedStart.key.store)
            assertEquals(failedStart.copy(stage = Stage.Failed), repository.receipts.receive())
            val failed = observations.awaitMatching { it.inputKind == "command-failed" }
            first.awaitIdle()
            assertEquals(registration(hub, failedStart.key).origin, failed.parent)
            assertEquals(failedStart.key.command, (failed.provenance as TraceProvenance.Command).id)
            assertEquals("RepositoryFailure", failed.attributes().getValue("actron.failure.type"))
            assertEquals(setOf(StateId("Success")), second.currentState.configuration.active)
            assertTrue(hub.snapshot().none { it.incomplete })
            assertFalse(hub.snapshot().toString().contains("PRIVATE-"))
            assertFalse(repository.history.toString().contains("PRIVATE-"))
            assertTrue(repository.history.all { it.thread == repositoryThread })
            assertEquals(6, repository.history.size)
        } finally {
            first.closeAndJoin()
            second.closeAndJoin()
        }
    }

    private fun CoroutineScope.newStore(
        definition: Machine<Request, Input, Request, Event>,
        store: StoreInstanceId,
        hub: CausalTraceHub,
        repository: SharedRepository,
    ) = MachineStore(
        definition,
        Request.Delayed,
        CommandHandler<Request, Input> { envelope, results ->
            // The composition root supplies the distinct Store identity; the executor
            // supplies the immutable command ID. The repository receives both explicitly.
            val correlation = OperationKey(store, envelope.id)
            results.result(repository.fetch(envelope.command, correlation, results))
        },
        this,
        coroutineContext = Dispatchers.Default,
        observers = listOf(hub.observer(definition, store)),
    ) {
        exceptionHandler(ExceptionHandler { error -> check(error is RepositoryFailure) })
    }

    private fun registration(
        hub: CausalTraceHub,
        key: OperationKey,
    ): CausalTraceEvent = hub.snapshot().single { it.origin.store == key.store && key.command in it.commands }

    private suspend fun Channel<CausalTraceEvent>.awaitResult(key: OperationKey): CausalTraceEvent =
        awaitMatching {
            it.origin.store == key.store && it.inputKind == "command-result" && it.provenance == TraceProvenance.Command(key.command)
        }

    private suspend fun Channel<CausalTraceEvent>.awaitMatching(predicate: (CausalTraceEvent) -> Boolean): CausalTraceEvent {
        while (true) {
            val event = receive()
            if (predicate(event)) return event
        }
    }

    private data class OperationKey(
        val store: StoreInstanceId,
        val command: CommandId,
    )

    private enum class Stage { Started, Succeeded, Cancelled, Failed }

    private data class Receipt(
        val key: OperationKey,
        val stage: Stage,
        val thread: Long,
    )

    private class RepositoryFailure : IllegalStateException("PRIVATE-REPOSITORY-FAILURE")

    private class SharedRepository(
        private val dispatcher: CoroutineDispatcher,
    ) {
        val receipts = Channel<Receipt>(8)
        val lateSink = CompletableDeferred<ResultSink<Input>>()
        val releaseSuccess = CompletableDeferred<Unit>()

        // Only the repository dispatcher writes this metadata journal. Test reads it
        // after terminal signals and Store idle. No request or response is recorded.
        val history = mutableListOf<Receipt>()

        suspend fun fetch(
            request: Request,
            key: OperationKey,
            results: ResultSink<Input>,
        ): Input.Found {
            val commandThread = checkNotNull(Thread.currentThread())
            return withContext(dispatcher) {
                assertNotEquals(commandThread, checkNotNull(Thread.currentThread()))
                record(key, Stage.Started)
                try {
                    when (request) {
                        Request.Delayed -> {
                            lateSink.complete(results)
                            awaitCancellation()
                        }

                        Request.Success -> {
                            releaseSuccess.await()
                            record(key, Stage.Succeeded)
                            Input.Found("PRIVATE-SUCCESS-RESPONSE")
                        }

                        Request.Failure -> {
                            record(key, Stage.Failed)
                            throw RepositoryFailure()
                        }
                    }
                } catch (error: CancellationException) {
                    record(key, Stage.Cancelled)
                    throw error
                }
            }
        }

        private fun record(
            key: OperationKey,
            stage: Stage,
        ) {
            val receipt = Receipt(key, stage, checkNotNull(Thread.currentThread()).id)
            check(history.size < 8) { "Unexpected unbounded test repository history" }
            history += receipt
            receipts.trySend(receipt).getOrThrow()
        }
    }

    private enum class Request { Delayed, Success, Failure }

    private sealed interface Input : Action {
        data class Load(
            val request: Request,
        ) : Input

        data class Found(
            val payload: String,
        ) : Input

        data object Cancel : Input

        data object Ping : Input
    }

    private fun machine(): Machine<Request, Input, Request, Event> {
        val idle = StateId("Idle")
        val loading = StateId("Loading")
        val success = StateId("Success")
        val chart =
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(loading), AtomicState(success)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<Input.Load>("load"), effect = EffectKey("loading")),
                    Transition(loading, idle, ActionMatcher.of<Input.Cancel>("cancel")),
                    Transition(loading, success, ActionMatcher.of<Input.Found>("found")),
                ),
            )
        return Machine(DefinitionId("repository-witness"), DefinitionVersion("1"), chart) {
            effect("loading") { _, action -> (action as Input.Load).request }
            onEnter(loading) { command(context) }
        }
    }
}
