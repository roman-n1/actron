package actron.decompose

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.machine.Admission
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.CommandId
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.MachineInput
import actron.statechart.machine.typedStateMachine
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.instancekeeper.InstanceKeeperDispatcher
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RetainedMachineTest {
    private data class Counter(
        val count: Int = 0,
    )

    private data object Increment : Action

    private sealed interface Output : Event

    private fun machine(startCommand: Boolean = true) =
        typedStateMachine<Counter, Increment, String, Output>(
            DefinitionId("counter"),
            DefinitionVersion("1"),
            Counter(),
        ) {
            state<Counter> {
                onEnter { if (startCommand) command("wait") }
                internal<Increment> { value, _ -> value.copy(count = value.count + 1) }
            }
        }

    @Test
    fun retainedInstallationStartsOnceAndKeeperClosesCommands() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            var started = 0
            var cancelled = 0
            val handler =
                CommandHandler<String, Increment> { _, _ ->
                    started++
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled++
                    }
                }

            fun install() =
                DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                    "counter",
                    machine(),
                    Counter(),
                    handler,
                    coroutineContext = coroutineContext,
                    initialActions = listOf(Increment),
                )
            val store = install()
            testScheduler.runCurrent()
            assertEquals(1, store.state.value.context.count)
            assertSame(store, install())
            testScheduler.runCurrent()
            assertEquals(1, started)
            assertEquals(1, store.state.value.context.count)
            keeper.destroy()
            testScheduler.runCurrent()
            assertEquals(1, cancelled)
        }

    private class ActivityObserver : DecisionObserver<Counter, Increment, String, Output> {
        val commits = mutableListOf<MachineInput<Increment>>()
        val closed = mutableListOf<Pair<List<CommandId>, List<CommandId>>>()

        override fun onCommitted(
            input: InputAttribution,
            machineInput: MachineInput<Increment>,
            decision: Decision<Counter, String, Output>,
        ) {
            commits += machineInput
        }

        override fun onClosed(
            queued: List<CommandId>,
            running: List<CommandId>,
        ) {
            closed += queued to running
        }
    }

    @Test
    fun deferredRetainedMachineStartsOnlyOnRequestAndKeepsBothObservers() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            val definition = machine()
            val restored = ActivityObserver()
            val recorded = ActivityObserver()
            var restorations = 0
            var preparations = 0
            var started = 0
            var cancelled = 0
            val handler =
                CommandHandler<String, Increment> { _, _ ->
                    started++
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled++
                    }
                }
            val restoration =
                MachineRestoration<Counter, Increment, String, Output>(
                    observers = { _, _ -> listOf(restored) },
                ) { machine, initial ->
                    restorations++
                    ExecutorCheckpoint.initial(machine.initialSnapshot(initial))
                }
            val recording =
                MachineRecording<Counter, Increment, String, Output> { _, _, commands ->
                    preparations++
                    MachineDiagnostics(commands, observers = listOf(recorded))
                }

            fun install(
                start: Boolean,
                initial: Counter = Counter(),
            ) = DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                "deferred",
                definition,
                initial,
                handler,
                restoration = restoration,
                recording = recording,
                coroutineContext = coroutineContext,
                start = start,
            )

            val store = install(start = false)
            try {
                testScheduler.runCurrent()
                assertFalse(store.currentState.isStarted)
                assertEquals(0, started)
                assertTrue(restored.commits.isEmpty() && recorded.commits.isEmpty())

                assertSame(store, install(start = true, initial = Counter(99)))
                testScheduler.runCurrent()
                assertFalse(store.currentState.isStarted, "reattachment must not start a deferred retained instance")
                assertEquals(Counter(), store.currentState.context)
                assertEquals(1, restorations)
                assertEquals(1, preparations)

                store.start()
                testScheduler.runCurrent()
                assertTrue(store.currentState.isStarted)
                assertEquals(1, started)
                assertEquals(Admission.Accepted, store.admit(Increment))
                testScheduler.runCurrent()
                assertEquals(Counter(1), store.currentState.context)
                assertEquals(2, restored.commits.size)
                assertTrue(restored.commits.first() is MachineInput.Start)
                assertTrue(restored.commits.last() is MachineInput.Dispatch)
                assertEquals(restored.commits, recorded.commits)
            } finally {
                keeper.destroy()
                testScheduler.runCurrent()
            }
            assertEquals(Admission.Closed, store.admit(Increment))
            assertEquals(1, cancelled)
            assertEquals(listOf(emptyList<CommandId>() to listOf(CommandId(1))), restored.closed)
            assertEquals(restored.closed, recorded.closed)
        }

    @Test
    fun eagerInstallationStartsWithoutAnInitialActionOrStateCollector() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            val observer = ActivityObserver()
            var started = 0
            var cancelled = 0
            try {
                val store =
                    DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                        "eager",
                        machine(),
                        Counter(),
                        CommandHandler { _, _ ->
                            started++
                            try {
                                awaitCancellation()
                            } finally {
                                cancelled++
                            }
                        },
                        recording = MachineRecording { _, _, handler -> MachineDiagnostics(handler, observers = listOf(observer)) },
                        coroutineContext = coroutineContext,
                    )
                testScheduler.runCurrent()
                assertEquals(1, started, "eager installation starts even without dispatch or a state subscriber")
                assertTrue(store.currentState.isStarted)
                assertEquals(1, observer.commits.size)
                assertTrue(observer.commits.single() is MachineInput.Start)
            } finally {
                keeper.destroy()
                testScheduler.runCurrent()
            }
            assertEquals(1, cancelled)
        }

    @Test
    fun deferredInstallationRejectsInitialActionsWithoutCreatingAnInstance() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            val definition = machine()
            var preparations = 0
            val recording =
                MachineRecording<Counter, Increment, String, Output> { _, _, handler ->
                    preparations++
                    MachineDiagnostics(handler)
                }
            try {
                val component = DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper)
                assertFailsWith<IllegalArgumentException> {
                    component.retainedMachine(
                        "deferred",
                        definition,
                        Counter(),
                        CommandHandler { _, _ -> awaitCancellation() },
                        recording = recording,
                        coroutineContext = coroutineContext,
                        initialActions = listOf(Increment),
                        start = false,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(0, preparations)
                val store =
                    component.retainedMachine(
                        "deferred",
                        definition,
                        Counter(),
                        CommandHandler { _, _ -> awaitCancellation() },
                        recording = recording,
                        coroutineContext = coroutineContext,
                        start = false,
                    )
                testScheduler.runCurrent()
                assertFalse(store.currentState.isStarted)
                assertEquals(1, preparations)
            } finally {
                keeper.destroy()
                testScheduler.runCurrent()
            }
        }

    @Test
    fun checkpointRestoresWithoutRecordingAndDoesNotRepeatInitialActions() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            val definition = machine(startCommand = false)
            val started =
                definition
                    .decide(
                        definition.initialSnapshot(Counter(9)),
                        actron.statechart.machine.MachineInput
                            .Start(actron.statechart.machine.MachineTime.Zero),
                    ).snapshot
            val checkpoint = ExecutorCheckpoint<Counter, String>(started, actron.statechart.machine.MachineTime.Zero)
            val store =
                DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                    "restored",
                    definition,
                    Counter(),
                    CommandHandler { _, _ -> awaitCancellation() },
                    restoration = MachineRestoration { _, _ -> checkpoint },
                    coroutineContext = coroutineContext,
                    initialActions = listOf(Increment),
                )
            testScheduler.runCurrent()
            assertEquals(9, store.state.value.context.count)
            store.dispatch(Increment)
            testScheduler.runCurrent()
            assertEquals(10, store.state.value.context.count)
            keeper.destroy()
        }

    @Test
    fun rejectsForeignFreshCheckpointBeforeStartingAnything() =
        runTest {
            val keeper = InstanceKeeperDispatcher()
            val definition = machine(startCommand = false)
            val foreign = ExecutorCheckpoint.initial<Counter, String>(definition.initialSnapshot(Counter()).copy(definition = DefinitionId("foreign")))
            try {
                assertFailsWith<IllegalArgumentException> {
                    DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                        "foreign",
                        definition,
                        Counter(),
                        CommandHandler { _, _ -> awaitCancellation() },
                        restoration = MachineRestoration { _, _ -> foreign },
                        coroutineContext = coroutineContext,
                    )
                }
            } finally {
                keeper.destroy()
            }
        }
}
