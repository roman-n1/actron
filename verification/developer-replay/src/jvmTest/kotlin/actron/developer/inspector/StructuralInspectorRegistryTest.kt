package actron.developer.inspector

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.test.awaitIdle
import actron.test.dispatchAndAwait
import actron.test.startAndAwait
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StructuralInspectorRegistryTest {
    @Test
    fun actualHeterogeneousStoresExposeOnlyStructuralSelectedMetadata(): Unit =
        runBlocking {
            withTimeout(15_000) {
                val registry = StructuralInspectorRegistry()
                val switch = consumerDefinition()
                val first = registerSwitch(registry, switch, "first", "PRIVATE-ONE")
                val second = registerSwitch(registry, switch, "second", "PRIVATE-TWO")
                val commandStarted = CompletableDeferred<String>()
                val finishCommand = CompletableDeferred<Unit>()
                val commandCalls = AtomicInteger()
                val machine = commandMachine()
                val third =
                    registry.register("third", machine) { observer ->
                        MachineStore(
                            machine,
                            "PRIVATE-CONTEXT",
                            CommandHandler<String, WorkAction> { envelope, results ->
                                commandCalls.incrementAndGet()
                                commandStarted.complete(envelope.command)
                                finishCommand.await()
                                results.result(WorkAction.Done)
                            },
                            this,
                            observers = listOf(observer),
                        )
                    }
                try {
                    val selected = mutableListOf("first", "second", "third")
                    val selection = registry.freeze(selected)
                    selected.clear()
                    assertEquals(listOf("first", "second", "third"), selection.vocabulary().map { it.instance })
                    assertEquals(0, commandCalls.get())
                    assertFailsWith<IllegalArgumentException> { selection.grant() }
                    assertFalse(first.state.value.isStarted)
                    assertFalse(second.state.value.isStarted)
                    assertFalse(third.state.value.isStarted)
                    first.startAndAwait()
                    second.startAndAwait()
                    third.startAndAwait()
                    assertEquals(0, commandCalls.get())
                    val group = selection.grant()
                    try {
                        assertEquals(
                            listOf("Off", "Off", "Idle"),
                            group.snapshot().map {
                                it.frames
                                    .single()
                                    .active
                                    .single()
                            },
                        )
                        first.dispatchAndAwait(ConsumerAction.Toggle)
                        third.dispatchAndAwait(WorkAction.Load)
                        assertEquals("PRIVATE-CONTEXT", commandStarted.await())
                        val middle = group.snapshot()
                        assertEquals(
                            listOf("On", "Off", "Loading"),
                            middle.map {
                                it.frames
                                    .last()
                                    .active
                                    .single()
                            },
                        )
                        assertEquals(listOf("1", "1", "1"), middle.map { it.definition.version })
                        assertEquals("registry-command", middle.last().definition.definition)
                        assertEquals(1, commandCalls.get())
                        finishCommand.complete(Unit)
                        third.awaitIdle()
                        val payload = MetadataGroupWire.snapshot(MetadataGroupSlot.Attached(group)).toString()
                        assertTrue(payload.contains("Done"))
                        assertFalse(payload.contains("PRIVATE-"))
                        assertFalse(MetadataGroupWire.vocabulary(selection.vocabulary()).toString().contains("PRIVATE-"))
                        assertEquals(1, commandCalls.get())
                    } finally {
                        group.close()
                    }
                    val subset = registry.freeze(listOf("second")).grant()
                    try {
                        assertEquals(listOf("second"), subset.discover().map { it.instance })
                        assertIs<InspectorMetadataRead.Closed>(subset.read("first"))
                    } finally {
                        subset.close()
                    }
                } finally {
                    finishCommand.complete(Unit)
                    registry.close()
                    first.closeAndJoin()
                    second.closeAndJoin()
                    third.closeAndJoin()
                }
            }
        }

    @Test
    fun grantDuringPublishedCommitBeforeObserverDoesNotDuplicateBaseline(): Unit =
        runBlocking {
            withTimeout(15_000) {
                val registry = StructuralInspectorRegistry()
                val definition = consumerDefinition()
                val barrier = CommitBarrier()
                val store =
                    registry.register("first", definition) { observer ->
                        MachineStore(definition, ConsumerState.Off("PRIVATE-LAG"), this, coroutineContext = Dispatchers.Default, observers = listOf(barrier, observer))
                    }
                try {
                    store.startAndAwait()
                    barrier.arm()
                    store.dispatch(ConsumerAction.Toggle)
                    barrier.awaitEntered()
                    val published = store.state.value
                    assertEquals(setOf(StateId("On")), published.configuration.active)
                    val selection = registry.freeze(listOf("first"))
                    val expected = listOf(InspectorMetadataFrame(1, listOf("On"), emptyList()))
                    val old = selection.grant()
                    try {
                        assertEquals(expected, assertIs<InspectorMetadataRead.Attached>(old.read("first")).frames)
                    } finally {
                        old.close()
                    }
                    // Regrant while the same callback is still held by the earlier observer.
                    val group = selection.grant()
                    try {
                        old.close()
                        assertIs<InspectorMetadataRead.Closed>(old.read("first"))
                        assertEquals(expected, assertIs<InspectorMetadataRead.Attached>(group.read("first")).frames)
                        barrier.release()
                        store.awaitIdle()
                        val afterLateCallback = assertIs<InspectorMetadataRead.Attached>(group.read("first"))
                        assertEquals(expected, afterLateCallback.frames, "Callback at baseline revision was already represented")
                        assertEquals(1L, afterLateCallback.knownThrough)
                        store.dispatchAndAwait(ConsumerAction.Toggle)
                        val next = assertIs<InspectorMetadataRead.Attached>(group.read("first"))
                        assertEquals(listOf(1L, 2L), next.frames.map { it.ordinal })
                        assertEquals(InspectorMetadataFrame(2, listOf("Off"), listOf(1)), next.frames.last())
                        assertEquals(published.revision + 1, store.state.value.revision)
                    } finally {
                        barrier.release()
                        group.close()
                    }
                } finally {
                    barrier.release()
                    registry.close()
                    store.closeAndJoin()
                }
            }
        }

    @Test
    fun partialGrantUnwindsAndOldAttachmentCannotReadOrReleaseReplacement(): Unit =
        runBlocking {
            withTimeout(15_000) {
                val registry = StructuralInspectorRegistry()
                val definition = consumerDefinition()
                val first = registerSwitch(registry, definition, "first", "PRIVATE-FIRST")
                val second = registerSwitch(registry, definition, "second", "PRIVATE-SECOND")
                try {
                    first.startAndAwait()
                    val selection = registry.freeze(listOf("first", "second"))
                    assertFailsWith<IllegalArgumentException> { selection.grant() }
                    assertFalse(second.state.value.isStarted)
                    second.startAndAwait()
                    val old = selection.grant()
                    old.close()
                    val fresh = selection.grant()
                    try {
                        old.close()
                        assertIs<InspectorMetadataRead.Closed>(old.read("first"))
                        first.dispatchAndAwait(ConsumerAction.Toggle)
                        first.dispatchAndAwait(ConsumerAction.Toggle)
                        first.dispatchAndAwait(ConsumerAction.Toggle)
                        val latest = assertIs<InspectorMetadataRead.Attached>(fresh.read("first"))
                        assertEquals(listOf(1L, 4L), latest.frames.map { it.ordinal }, "Retain baseline, report intermediate gaps")
                        assertEquals(1L, assertIs<InspectorMetadataRead.Attached>(fresh.read("second")).knownThrough)
                        registry.close()
                        assertIs<InspectorMetadataRead.Closed>(fresh.read("first"))
                        assertIs<InspectorMetadataRead.Closed>(fresh.read("second"))
                        assertFailsWith<IllegalStateException> { selection.grant() }
                        // Registry owns observation, never the application's Store lifetime.
                        first.dispatchAndAwait(ConsumerAction.Toggle)
                        assertEquals(setOf(StateId("Off")), first.state.value.configuration.active)
                    } finally {
                        fresh.close()
                    }
                } finally {
                    registry.close()
                    first.closeAndJoin()
                    second.closeAndJoin()
                }
            }
        }

    @Test
    fun validatesProducerIdentifiersSelectionAndRegistryBoundsBeforeFactoryOrGrant(): Unit =
        runBlocking {
            val registry = StructuralInspectorRegistry()
            val definition = consumerDefinition()
            val stores = mutableListOf<MachineStore<ConsumerState, ConsumerAction, Unit, Nothing>>()
            val calls = AtomicInteger()
            try {
                for (index in 1..8) {
                    stores +=
                        registry.register("store-$index", definition) { observer ->
                            calls.incrementAndGet()
                            MachineStore(definition, ConsumerState.Off("PRIVATE-ID"), this, observers = listOf(observer))
                        }
                }
                assertFailsWith<IllegalArgumentException> {
                    registry.register("ninth", definition) { error("Out-of-bound factory must not run") }
                }
                assertFailsWith<IllegalArgumentException> { registry.freeze(emptyList()) }
                assertFailsWith<IllegalArgumentException> { registry.freeze(listOf("store-1", "store-1")) }
                assertFailsWith<IllegalArgumentException> { registry.freeze(listOf("unknown")) }
                val chosen = registry.freeze(listOf("store-1"))
                assertEquals(1, chosen.vocabulary().size)
                assertEquals(8, calls.get())
                assertFailsWith<IllegalStateException> {
                    registry.register("late", definition) { error("Frozen factory must not run") }
                }
            } finally {
                registry.close()
                stores.forEach { it.closeAndJoin() }
            }
            val fresh = StructuralInspectorRegistry()
            try {
                assertFailsWith<IllegalArgumentException> {
                    fresh.register("unsafe private", definition) { error("Factory must not run for invalid identifier") }
                }
                val first = registerSwitch(fresh, definition, "opaque-a", "PRIVATE-A")
                try {
                    assertFailsWith<IllegalArgumentException> {
                        fresh.register("opaque-a", definition) { error("Duplicate factory must not run") }
                    }
                } finally {
                    first.closeAndJoin()
                }
            } finally {
                fresh.close()
            }
        }

    @Test
    fun rejectsInvalidGraphVocabularyAndOversizedSelectionBeforeAttachment() =
        runBlocking {
            val registry = StructuralInspectorRegistry()
            val stores = mutableListOf<MachineStore<String, WorkAction, Unit, Event>>()
            try {
                val invalid =
                    listOf(
                        vocabularyMachine("unsafe definition", "1", listOf("Node")),
                        vocabularyMachine("safe-definition", "unsafe version", listOf("Node")),
                        vocabularyMachine("safe-definition", "1", listOf("unsafe node")),
                        vocabularyMachine("safe-definition", "1", (1..129).map { "Node-$it" }),
                    )
                invalid.forEach { machine ->
                    assertFailsWith<IllegalArgumentException> {
                        registry.register("safe-instance", machine) { error("Invalid vocabulary reached factory") }
                    }
                }
                val large = vocabularyMachine("large", "1", (1..128).map { "Node-$it".padEnd(128, 'x') })
                for (index in 1..4) {
                    stores +=
                        registry.register("large-$index", large) { observer ->
                            MachineStore(large, "PRIVATE-NEVER-START", CommandHandler<Unit, WorkAction> { _, _ -> error("No commands") }, this, observers = listOf(observer))
                        }
                }
                assertFailsWith<IllegalArgumentException> { registry.freeze((1..4).map { "large-$it" }) }
                val valid = registry.freeze(listOf("large-1"))
                assertEquals(
                    128,
                    valid
                        .vocabulary()
                        .single()
                        .nodeIds()
                        .size,
                )
                assertTrue(stores.none { it.state.value.isStarted })
            } finally {
                registry.close()
                stores.forEach { it.closeAndJoin() }
            }
        }

    @Test
    fun reentrantFactoryCannotOverwriteOrExpandFreezeAndFailedFactoryLeavesNoGhost(): Unit =
        runBlocking {
            val registry = StructuralInspectorRegistry()
            val definition = consumerDefinition()
            val stores = mutableListOf<MachineStore<ConsumerState, ConsumerAction, Unit, Nothing>>()
            val nestedFactories = AtomicInteger()
            try {
                for (index in 1..7) {
                    stores += registerSwitch(registry, definition, "store-$index", "PRIVATE-NEVER-START")
                }
                val factoryFailure = IllegalStateException("synthetic factory failure")
                val thrown =
                    assertFailsWith<IllegalStateException> {
                        registry.register("outer", definition) { throw factoryFailure }
                    }
                assertSame(factoryFailure, thrown)
                stores +=
                    registry.register("outer", definition) { observer ->
                        assertFailsWith<IllegalStateException> {
                            registry.register("outer", definition) {
                                nestedFactories.incrementAndGet()
                                error("Duplicate nested factory")
                            }
                        }
                        assertFailsWith<IllegalStateException> {
                            registry.register("nested", definition) {
                                nestedFactories.incrementAndGet()
                                error("Over-capacity nested factory")
                            }
                        }
                        assertEquals(0, nestedFactories.get(), "Reentrant factory must not run")
                        assertFailsWith<IllegalStateException> { registry.freeze(listOf("store-1")) }
                        assertFailsWith<IllegalStateException> { registry.close() }
                        MachineStore(definition, ConsumerState.Off("PRIVATE-OUTER"), this, observers = listOf(observer))
                    }
                assertEquals(8, registry.freeze((1..7).map { "store-$it" } + "outer").vocabulary().size)
                assertFailsWith<IllegalArgumentException> { registry.freeze(listOf("nested")) }
                assertTrue(stores.none { it.state.value.isStarted })
            } finally {
                registry.close()
                stores.forEach { it.closeAndJoin() }
            }
        }

    private fun vocabularyMachine(
        id: String,
        version: String,
        names: List<String>,
    ): Machine<String, WorkAction, Unit, Event> {
        val nodes = names.map { AtomicState(StateId(it)) }
        return Machine(DefinitionId(id), DefinitionVersion(version), StateChartDefinition(nodes.first().id, nodes, emptyList())) {}
    }

    private fun CoroutineScope.registerSwitch(
        registry: StructuralInspectorRegistry,
        definition: Machine<ConsumerState, ConsumerAction, Unit, Nothing>,
        instance: String,
        privateLabel: String,
    ): MachineStore<ConsumerState, ConsumerAction, Unit, Nothing> =
        registry.register(instance, definition) { observer ->
            MachineStore(definition, ConsumerState.Off(privateLabel), CommandHandler<Unit, ConsumerAction> { _, _ -> error("No commands") }, this, observers = listOf(observer))
        }

    private class CommitBarrier : DecisionObserver<ConsumerState, ConsumerAction, Unit, Nothing> {
        private val armed = AtomicBoolean(false)
        private val entered = CountDownLatch(1)
        private val proceed = CountDownLatch(1)

        fun arm() = armed.set(true)

        fun awaitEntered() = check(entered.await(5, TimeUnit.SECONDS))

        fun release() = proceed.countDown()

        override fun onCommitted(
            input: InputAttribution,
            machineInput: MachineInput<ConsumerAction>,
            decision: Decision<ConsumerState, Unit, Nothing>,
        ) {
            if (armed.compareAndSet(true, false)) {
                entered.countDown()
                check(proceed.await(5, TimeUnit.SECONDS))
            }
        }
    }

    private sealed interface WorkAction : Action {
        data object Load : WorkAction

        data object Done : WorkAction
    }

    private fun commandMachine(): Machine<String, WorkAction, String, Event> {
        val idle = StateId("Idle")
        val loading = StateId("Loading")
        val done = StateId("Done")
        val chart =
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(loading), AtomicState(done)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<WorkAction.Load>("load"), effect = EffectKey("start-command")),
                    Transition(loading, done, ActionMatcher.of<WorkAction.Done>("done")),
                ),
            )
        return Machine(DefinitionId("registry-command"), DefinitionVersion("1"), chart) {
            effect("start-command") { context, _ -> context }
            onEnter(loading) { command(context) }
        }
    }
}
