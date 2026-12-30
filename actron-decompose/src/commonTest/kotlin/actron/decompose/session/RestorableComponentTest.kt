package actron.decompose.session

import actron.core.Action
import actron.core.Event
import actron.statechart.machine.Admission
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.typedStateMachine
import actron.test.dispatchAndAwait
import actron.test.startAndAwait
import actron.timetravel.RecordingCodec
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.decompose.router.stack.StackNavigation
import com.arkivanov.decompose.router.stack.childStack
import com.arkivanov.decompose.router.stack.push
import com.arkivanov.essenty.instancekeeper.InstanceKeeper
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import com.arkivanov.essenty.statekeeper.SerializableContainer
import com.arkivanov.essenty.statekeeper.StateKeeperDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class RestorableComponentTest {
    @Serializable private data object Tick : Action

    @Serializable private data object Output : Event

    @Serializable private enum class Route { Search, Detail }

    private val definition =
        SessionMachine(
            typedStateMachine<Int, Tick, Unit, Output>(DefinitionId("screen"), DefinitionVersion("1"), 0) {
                state<Int> { internal<Tick> { value, _ -> value + 1 } }
            },
            RecordingCodec(Int.serializer(), Tick.serializer(), Unit.serializer(), Output.serializer()),
        )

    @Test
    fun ordinaryChildStackRestoresWithoutAnApplicationNavigationAdapter() =
        runTest {
            val lifecycle = LifecycleRegistry().apply { resume() }
            val host =
                RestorableComponent(
                    DefaultComponentContext(lifecycle),
                    "demo",
                    "1",
                    listOf(definition),
                    coroutineContext,
                ) { DemoRoot(it, definition) }
            try {
                val original = host.component.value
                val search = original.stack.value.active.instance
                search.dispatchAndAwait(Tick)
                val saved = host.encode(host.checkpoint())
                original.navigation.push(Route.Detail)
                original.stack.value.active.instance
                    .dispatchAndAwait(Tick)
                host.continueFrom(host.decode(saved))
                val restored = host.component.value
                restored.stack.value.active.instance
                    .startAndAwait()
                assertNotSame(original, restored)
                assertEquals(Route.Search, restored.stack.value.active.configuration)
                assertEquals(1, restored.stack.value.active.instance.state.value.context)
                assertEquals(Admission.Closed, search.admit(Tick))
                restored.navigation.push(Route.Detail)
                restored.stack.value.active.instance
                    .dispatchAndAwait(Tick)
                assertEquals(1, restored.stack.value.active.instance.state.value.context)
            } finally {
                host.close()
                lifecycle.destroy()
            }
        }

    @Test
    fun failedReplacementClosesPartialGenerationAndAllowsRetryOfTheSameCheckpoint() =
        runTest {
            val lifecycle = LifecycleRegistry().apply { resume() }
            val roots = mutableListOf<DemoRoot>()
            val destroyed = mutableListOf<Int>()
            val boom = IllegalStateException("replacement child factory failed")
            val host =
                RestorableComponent(DefaultComponentContext(lifecycle), "demo", "1", listOf(definition), coroutineContext) { context ->
                    val index = roots.size
                    context.instanceKeeper.put(
                        "generation-receipt",
                        object : InstanceKeeper.Instance {
                            override fun onDestroy() {
                                destroyed += index
                            }
                        },
                    )
                    val root = DemoRoot(context, definition)
                    roots += root
                    if (index == 1) throw boom
                    root
                }
            try {
                val original = host.component.value
                val initial = original.stack.value.active.instance
                initial.dispatchAndAwait(Tick)
                val saved = host.checkpoint()

                assertEquals(boom.message, assertFailsWith<IllegalStateException> { host.continueFrom(saved) }.message)
                assertEquals(2, roots.size)
                val partial =
                    roots
                        .last()
                        .stack.value.active.instance
                assertEquals(Admission.Closed, initial.admit(Tick), "a valid restore does not roll back to the old executor")
                assertEquals(Admission.Closed, partial.admit(Tick), "the failed replacement must not leave a live executor")
                assertEquals(listOf(1), destroyed, "the failed generation's keeper is destroyed once")
                assertSame(original, host.component.value, "the failed replacement is never published")

                host.continueFrom(saved)
                val restored = host.component.value
                assertEquals(3, roots.size)
                assertSame(roots.last(), restored)
                val store = restored.stack.value.active.instance
                store.startAndAwait()
                assertNotSame(initial, store)
                assertNotSame(partial, store)
                assertEquals(1, store.currentState.context)
                store.dispatchAndAwait(Tick)
                assertEquals(2, store.currentState.context)
                assertEquals(listOf(1, 0), destroyed)
            } finally {
                host.close()
                lifecycle.destroy()
            }
            assertEquals(listOf(1, 0, 2), destroyed)
        }

    @Test
    fun savedStateRestoresRouteAndStoresBeforeRendering() =
        runTest {
            val lifecycle = LifecycleRegistry().apply { resume() }
            val state = StateKeeperDispatcher()
            val host =
                RestorableComponent(DefaultComponentContext(lifecycle, stateKeeper = state), "demo", "1", listOf(definition), "session", coroutineContext) {
                    DemoRoot(it, definition)
                }
            val root = host.component.value
            root.stack.value.active.instance
                .dispatchAndAwait(Tick)
            root.navigation.push(Route.Detail)
            val detail = root.stack.value.active.instance
            detail.dispatchAndAwait(Tick)
            detail.dispatchAndAwait(Tick)

            val saved = Json.encodeToString(SerializableContainer.serializer(), state.save())
            lifecycle.destroy()

            val nextLifecycle = LifecycleRegistry().apply { resume() }
            val nextState = StateKeeperDispatcher(Json.decodeFromString(SerializableContainer.serializer(), saved))
            val restored =
                RestorableComponent(DefaultComponentContext(nextLifecycle, stateKeeper = nextState), "demo", "1", listOf(definition), "session", coroutineContext) {
                    DemoRoot(it, definition)
                }
            try {
                val stack = restored.component.value.stack.value
                assertEquals(Route.Detail, stack.active.configuration)
                assertEquals(2, stack.active.instance.state.value.context)
                assertEquals(
                    1,
                    stack.backStack
                        .single()
                        .instance.state.value.context,
                )
            } finally {
                nextLifecycle.destroy()
            }
        }

    @Test
    fun incompatibleCheckpointStartsFreshAndUnregistersWhenClosed() =
        runTest {
            val previous = StateKeeperDispatcher()
            previous.register("session", SavedSessionState.serializer()) { SavedSessionState.Complete("invalid checkpoint") }
            val state = StateKeeperDispatcher(previous.save())
            val lifecycle = LifecycleRegistry().apply { resume() }
            val host =
                RestorableComponent(DefaultComponentContext(lifecycle, stateKeeper = state), "demo", "1", listOf(definition), "session", coroutineContext) {
                    DemoRoot(it, definition)
                }
            try {
                val active = host.component.value.stack.value.active
                assertEquals(Route.Search, active.configuration)
                assertEquals(0, active.instance.state.value.context)
            } finally {
                lifecycle.destroy()
            }
            assertFalse(state.isRegistered("session"))
        }

    @Test
    fun parentDestructionClosesGenerationOnceAfterRepeatedCaptures() =
        runTest {
            val lifecycle = LifecycleRegistry()
            val host = RestorableComponent(DefaultComponentContext(lifecycle), "demo", "1", listOf(definition), coroutineContext) { DemoRoot(it, definition) }
            val store = host.component.value.stack.value.active.instance
            store.startAndAwait()
            host.checkpoint()
            host.checkpoint()
            lifecycle.resume()
            lifecycle.destroy()
            assertEquals(Admission.Closed, store.admit(Tick))
            host.close()
        }

    private class DemoRoot(
        context: ComponentContext,
        definition: SessionMachine<Int, Tick, Unit, Output>,
    ) : ComponentContext by context {
        val navigation = StackNavigation<Route>()
        val stack =
            childStack(
                source = navigation,
                serializer = Route.serializer(),
                initialConfiguration = Route.Search,
                handleBackButton = true,
                childFactory = { route, child -> child.sessionMachine(route.name, definition, 0) },
            )
    }
}
