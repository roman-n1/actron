@file:OptIn(ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.CompoundState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.test.VirtualMachineClock
import actron.test.startAndAwait
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A typed, per-executor prototype. Only test binaries contain controls or artificial outcomes. */
class CommandFaultControlTest {
    @Test
    fun typedFailureSkipsTheDelegateAndResetRestoresNormalExecution() =
        runTest {
            val injected = newFetch()
            val unaffected = newFetch()
            try {
                injected.control.rule = Rule.Fail
                sendFetch(injected)
                sendFetch(unaffected)
                assertEquals(Outcome.Offline, injected.outcome)
                assertEquals(0, injected.calls.size)
                assertEquals(Outcome.Loaded, unaffected.outcome)
                assertEquals(listOf(1), unaffected.calls)

                injected.control.reset()
                sendFetch(injected)
                assertEquals(Outcome.Loaded, injected.outcome)
                assertEquals(listOf(1), injected.calls)
            } finally {
                injected.store.closeAndJoin()
                unaffected.store.closeAndJoin()
            }
        }

    @Test
    fun delayUsesVirtualTimeBeforeDelegating() =
        runTest {
            val fetch = newFetch()
            try {
                fetch.control.rule = Rule.Delay(30.milliseconds)
                sendFetch(fetch)
                advanceTimeBy(29.milliseconds)
                runCurrent()
                assertEquals(Outcome.Loading, fetch.outcome)
                assertEquals(0, fetch.calls.size)
                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertEquals(Outcome.Loaded, fetch.outcome)
                assertEquals(listOf(1), fetch.calls)
            } finally {
                fetch.store.closeAndJoin()
            }
        }

    @Test
    fun timeoutAndClosingCancelDelaysWithoutStartingTheDelegate() =
        runTest {
            val timedOut = newFetch()
            val closed = newFetch()
            try {
                timedOut.control.rule = Rule.Delay(80.milliseconds)
                closed.control.rule = Rule.Delay(80.milliseconds)
                sendFetch(timedOut)
                sendFetch(closed)
                advanceTimeBy(20.milliseconds)
                runCurrent()
                closed.store.closeAndJoin()
                advanceTimeBy(30.milliseconds)
                runCurrent()
                assertEquals(Outcome.Timeout, timedOut.outcome)
                advanceTimeBy(80.milliseconds)
                runCurrent()
                assertEquals(0, timedOut.calls.size)
                assertEquals(0, closed.calls.size)

                timedOut.control.reset()
                sendFetch(timedOut)
                assertEquals(Outcome.Loaded, timedOut.outcome)
                assertEquals(listOf(1), timedOut.calls)
            } finally {
                timedOut.store.closeAndJoin()
                closed.store.closeAndJoin()
            }
        }

    private fun TestScope.newFetch(): FetchFixture {
        val calls = mutableListOf<Int>()
        val control =
            FetchFaultControl(
                CommandHandler<Fetch, Input> { envelope, results ->
                    calls += envelope.command.request
                    results.result(Input.Completed(Outcome.Loaded))
                },
            )
        val store =
            MachineStore(
                fetchMachine(),
                Outcome.Idle,
                control,
                backgroundScope,
                VirtualMachineClock.startingNow(testScheduler),
                StandardTestDispatcher(testScheduler),
            )
        return FetchFixture(store, control, calls)
    }

    private suspend fun TestScope.sendFetch(fixture: FetchFixture) {
        fixture.store.startAndAwait()
        fixture.store.dispatch(Input.Load)
        runCurrent()
    }

    private data class FetchFixture(
        val store: MachineStore<Outcome, Input, Fetch, NoEvent>,
        val control: FetchFaultControl,
        val calls: List<Int>,
    ) {
        val outcome: Outcome get() = store.currentState.context
    }

    private class FetchFaultControl(
        private val delegate: CommandHandler<Fetch, Input>,
    ) : CommandHandler<Fetch, Input> {
        private val active = MutableStateFlow<Rule>(Rule.Normal)

        var rule: Rule
            get() = active.value
            set(value) {
                active.value = value
            }

        fun reset() {
            rule = Rule.Normal
        }

        override suspend fun execute(
            command: CommandEnvelope<Fetch>,
            results: ResultSink<Input>,
        ) {
            when (val selected = rule) {
                Rule.Normal -> {
                    delegate.execute(command, results)
                }

                Rule.Fail -> {
                    results.result(Input.Completed(Outcome.Offline))
                }

                is Rule.Delay -> {
                    delay(selected.duration)
                    currentCoroutineContext().ensureActive()
                    delegate.execute(command, results)
                }
            }
        }
    }

    private sealed interface Rule {
        data object Normal : Rule

        data object Fail : Rule

        data class Delay(
            val duration: Duration,
        ) : Rule
    }

    private data class Fetch(
        val request: Int,
    )

    private enum class Outcome { Idle, Loading, Loaded, Offline, Timeout }

    private sealed interface Input : Action {
        data object Load : Input

        data class Completed(
            val outcome: Outcome,
        ) : Input
    }

    private data object NoEvent : Event

    private fun fetchMachine(): Machine<Outcome, Input, Fetch, NoEvent> {
        val root = StateId("Root")
        val idle = StateId("Idle")
        val loading = StateId("Loading")
        val chart =
            StateChartDefinition(
                root,
                listOf(CompoundState(root, initial = idle), AtomicState(idle, parent = root), AtomicState(loading, parent = root)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<Input.Load>("Load"), effect = EffectKey("loading")),
                    Transition(loading, idle, ActionMatcher.of<Input.Completed>("Completed"), effect = EffectKey("completed")),
                    Transition(loading, idle, Trigger.After(50.milliseconds), effect = EffectKey("timeout")),
                ),
            )
        return Machine(DefinitionId("command-fault-control"), DefinitionVersion("1"), chart) {
            effect("loading") { _, _ -> Outcome.Loading }
            effect("completed") { _, input -> (input as Input.Completed).outcome }
            effect("timeout") { _, _ -> Outcome.Timeout }
            onEnter(loading) { command(Fetch(1)) }
        }
    }
}
