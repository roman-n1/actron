package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.InputAttribution
import actron.core.InternalActronApi
import actron.observability.FailureDescriptor
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.FinalState
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.test.awaitIdle
import actron.test.dispatchAndAwait
import actron.test.startAndAwait
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class, InternalActronApi::class)
class MicrostepPublicationTest {
    private data object Go : Action

    private val idle = StateId("idle")
    private val checking = StateId("checking")
    private val done = StateId("done")
    private val failure = IllegalStateException("automatic effect rejected")
    private val chart =
        StateChartDefinition(
            idle,
            listOf(AtomicState(idle), AtomicState(checking), FinalState(done)),
            listOf(
                Transition(idle, checking, ActionMatcher.of<Go>("go"), effect = EffectKey("prepare")),
                Transition(checking, done, Trigger.Eventless, GuardKey("check"), EffectKey("finish")),
            ),
        )

    @Test
    fun liveDiagnosticsDoNotPublishAnyIntermediateState() =
        runTest {
            val plain = exercise(observeSteps = false, fail = false)
            val observed = exercise(observeSteps = true, fail = false)
            assertEquals(plain.outcome, observed.outcome)
            assertEquals(Publication(listOf(setOf(done)), 1, 0), observed.outcome.publication)
            assertEquals(listOf("prepare", "guard", "finish"), observed.outcome.evaluations)
            assertTrue(observed.outcome.reported.isEmpty())
            val description = observed.description.single()
            assertTrue(description.contains("idle → checking"))
            assertTrue(description.contains("checking → done"))
        }

    @Test
    fun liveDiagnosticsShowRollbackWithoutPublishingACommit() =
        runTest {
            val plain = exercise(observeSteps = false, fail = true)
            val observed = exercise(observeSteps = true, fail = true)
            assertEquals(plain.outcome, observed.outcome)
            assertEquals(Publication(emptyList(), 0, 1), observed.outcome.publication)
            assertEquals(listOf("prepare", "guard", "finish"), observed.outcome.evaluations)
            assertEquals(listOf(failure), observed.outcome.reported)
            assertTrue(observed.description.single().startsWith("Microsteps (decision: rolled back)"))
        }

    private fun machine(
        evaluations: MutableList<String>,
        fail: Boolean,
    ) = Machine<Int, Go, Nothing, Event>(DefinitionId("microstep-publication"), DefinitionVersion("1"), chart) {
        effect("prepare") { value, _ ->
            evaluations += "prepare"
            value + 1
        }
        guard("check") { snapshot, _ ->
            evaluations += "guard"
            snapshot.context == 1
        }
        effect("finish") { value, _ ->
            evaluations += "finish"
            if (fail) throw failure
            value + 1
        }
    }

    private suspend fun TestScope.exercise(
        observeSteps: Boolean,
        fail: Boolean,
    ): Result {
        val evaluations = mutableListOf<String>()
        val descriptions = mutableListOf<String>()
        val reported = mutableListOf<Throwable>()
        val snapshots = mutableListOf<Set<StateId>>()
        val decisions = CommitCounter()
        val observers =
            if (observeSteps) {
                listOf(decisions, decisionMicrostepDiagnostics<Int, Go, Nothing, Event> { _, text -> descriptions += text })
            } else {
                listOf(decisions)
            }
        val store =
            MachineStore(
                machine(evaluations, fail),
                0,
                CommandHandler<Nothing, Go> { _, _ -> },
                this,
                coroutineContext = StandardTestDispatcher(testScheduler),
                observers = observers,
            ) {
                exceptionHandler(ExceptionHandler { reported += it })
            }
        try {
            store.startAndAwait()
            val collector =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.state.collect { snapshots += it.configuration.active }
                }
            assertEquals(listOf(setOf(idle)), snapshots)
            snapshots.clear()
            descriptions.clear()
            store.dispatchAndAwait(Go)
            // The input can finish before the exception handler is reported to the test.
            store.awaitIdle()
            collector.cancel()
            assertEquals(if (fail) 0 else 2, store.currentState.context)
            return Result(Outcome(Publication(snapshots, decisions.commits, decisions.failures), evaluations, reported), descriptions)
        } finally {
            store.close()
        }
    }

    private class CommitCounter : DecisionObserver<Int, Go, Nothing, Event> {
        var commits = 0
            private set
        var failures = 0
            private set

        override fun onCommitted(
            input: InputAttribution,
            machineInput: MachineInput<Go>,
            decision: Decision<Int, Nothing, Event>,
        ) {
            if (machineInput is MachineInput.Dispatch) commits++
        }

        override fun onFailed(
            input: InputAttribution,
            machineInput: MachineInput<Go>,
            failure: FailureDescriptor,
        ) {
            if (machineInput is MachineInput.Dispatch) failures++
        }
    }

    private data class Publication(
        val states: List<Set<StateId>>,
        val commits: Int,
        val failures: Int,
    )

    private data class Outcome(
        val publication: Publication,
        val evaluations: List<String>,
        val reported: List<Throwable>,
    )

    private data class Result(
        val outcome: Outcome,
        val description: List<String>,
    )
}
