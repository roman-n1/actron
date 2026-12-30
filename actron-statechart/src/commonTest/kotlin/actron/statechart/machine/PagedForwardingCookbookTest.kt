package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Executable business scenario from the paged recipient-selection cookbook (Paging is an external owner). */
class PagedForwardingCookbookTest {
    private data class Batch(
        val operation: String,
        val recipients: Set<String>,
        val messages: Set<String>,
    ) {
        init {
            require(recipients.isNotEmpty())
            require(messages.isNotEmpty())
        }
    }

    private data class Attempt(
        val batch: Batch,
        val number: Int,
    )

    private sealed interface Phase {
        val query: String

        data class Picking(
            override val query: String = "",
            val selected: Set<String> = emptySet(),
        ) : Phase

        data class Sending(
            override val query: String,
            val attempt: Attempt,
            val confirmed: Set<String>,
        ) : Phase

        data class NeedsRetry(
            override val query: String,
            val remaining: Batch,
            val number: Int,
            val confirmed: Set<String>,
        ) : Phase

        data class Sent(
            override val query: String,
            val confirmed: Set<String>,
        ) : Phase
    }

    private sealed interface Input : Action {
        data class ToggleChat(
            val id: String,
        ) : Input

        data class ChangeQuery(
            val query: String,
        ) : Input

        data class Send(
            val operation: String,
            val messages: Set<String>,
        ) : Input

        data object Retry : Input

        data class Result(
            val attempt: Int,
            val confirmed: Set<String>,
            val retryable: Set<String>,
        ) : Input
    }

    private sealed interface Output : Event

    private fun Phase.Sending.matches(result: Input.Result): Boolean =
        result.attempt == attempt.number &&
            result.confirmed.intersect(result.retryable).isEmpty() &&
            result.confirmed + result.retryable == attempt.batch.recipients

    private fun machine() =
        typedStateMachine<Phase, Input, Attempt, Output>(
            DefinitionId("paged-forwarding"),
            DefinitionVersion("1"),
            Phase.Picking(),
        ) {
            state<Phase.Picking> {
                internal<Input.ToggleChat> { context, action ->
                    val picking = context as Phase.Picking
                    picking.copy(selected = if (action.id in picking.selected) picking.selected - action.id else picking.selected + action.id)
                }
                internal<Input.ChangeQuery> { context, action -> (context as Phase.Picking).copy(query = action.query) }
                on<Input.Send> {
                    guard("has-recipients-and-messages") { action -> (state as Phase.Picking).selected.isNotEmpty() && action.messages.isNotEmpty() }
                    target { action ->
                        val picking = state as Phase.Picking
                        Phase.Sending(
                            picking.query,
                            Attempt(Batch(action.operation, picking.selected.toSet(), action.messages.toSet()), number = 1),
                            confirmed = emptySet(),
                        )
                    }
                }
            }
            state<Phase.Sending> {
                onEnter { command((state as Phase.Sending).attempt) }
                on<Input.Result> {
                    guard("complete-current-attempt") { action -> (state as Phase.Sending).matches(action) && action.retryable.isEmpty() }
                    target { action ->
                        val sending = state as Phase.Sending
                        Phase.Sent(sending.query, sending.confirmed + action.confirmed)
                    }
                }
                on<Input.Result> {
                    guard("partial-current-attempt") { action -> (state as Phase.Sending).matches(action) && action.retryable.isNotEmpty() }
                    target { action ->
                        val sending = state as Phase.Sending
                        Phase.NeedsRetry(
                            sending.query,
                            sending.attempt.batch.copy(recipients = action.retryable.toSet()),
                            sending.attempt.number,
                            sending.confirmed + action.confirmed,
                        )
                    }
                }
            }
            state<Phase.NeedsRetry> {
                on<Input.Retry> {
                    target {
                        val retry = state as Phase.NeedsRetry
                        Phase.Sending(retry.query, Attempt(retry.remaining, retry.number + 1), retry.confirmed)
                    }
                }
            }
            state<Phase.Sent> {}
        }

    @Test
    fun idsSurviveFilteringAndPagesAndRetryNeverResendsConfirmedRecipients() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = CoroutineScope(dispatcher + SupervisorJob())
            val attempts = mutableListOf<Attempt>()
            val sinks = mutableMapOf<Int, ResultSink<Input>>()
            val store =
                MachineStore(
                    machine(),
                    Phase.Picking(),
                    CommandHandler<Attempt, Input> { envelope, results ->
                        attempts += envelope.command
                        sinks[envelope.command.number] = results
                        awaitCancellation()
                    },
                    owner,
                    coroutineContext = dispatcher,
                )
            try {
                fun dispatch(action: Input) {
                    assertEquals(Admission.Accepted, store.admit(action))
                    testScheduler.runCurrent()
                }
                store.start()
                testScheduler.runCurrent()
                dispatch(Input.Send("op", setOf("m1")))
                assertTrue(attempts.isEmpty(), "empty selection cannot send")
                assertIs<Phase.Picking>(store.currentState.context)

                // Only the screen owns loaded pages. A is unloaded when the B filter changes.
                var loadedChats = setOf("A")
                dispatch(Input.ToggleChat(loadedChats.single()))
                dispatch(Input.ChangeQuery("B"))
                loadedChats = setOf("B")
                dispatch(Input.ToggleChat(loadedChats.single()))
                assertEquals(setOf("A", "B"), assertIs<Phase.Picking>(store.currentState.context).selected)

                val messages = mutableSetOf("m1", "m2")
                dispatch(Input.Send("op", messages))
                messages.clear()
                val sent = Attempt(Batch("op", setOf("A", "B"), setOf("m1", "m2")), 1)
                assertEquals(listOf(sent), attempts)
                assertTrue(assertIs<Phase.Sending>(store.currentState.context).confirmed.isEmpty())
                dispatch(Input.Send("other-op", setOf("different")))
                assertEquals(listOf(sent), attempts, "a second Send is not a second write")

                // A delivered, B explicitly retryable. The operation and message snapshot remain frozen.
                sinks.getValue(1).result(Input.Result(1, setOf("A"), setOf("B")))
                testScheduler.runCurrent()
                val retry = assertIs<Phase.NeedsRetry>(store.currentState.context)
                assertEquals(sent.batch.copy(recipients = setOf("B")), retry.remaining)
                assertEquals(setOf("A"), retry.confirmed)
                dispatch(Input.Retry)
                val second = Attempt(retry.remaining, 2)
                assertEquals(listOf(sent, second), attempts)

                // Both the old command owner and the stale attempt in an external action are rejected.
                val beforeLate = store.currentState
                sinks.getValue(1).result(Input.Result(1, setOf("B"), emptySet()))
                testScheduler.runCurrent()
                dispatch(Input.Result(1, setOf("B"), emptySet()))
                assertEquals(beforeLate, store.currentState)
                sinks.getValue(2).result(Input.Result(2, setOf("B"), emptySet()))
                testScheduler.runCurrent()
                assertEquals(Phase.Sent("B", setOf("A", "B")), store.currentState.context)
                assertEquals(listOf(sent, second), attempts)
            } finally {
                store.close()
                owner.cancel()
                testScheduler.runCurrent()
            }
        }
}
