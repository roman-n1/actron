package actron.compose

import actron.core.Store
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StoreOwnershipTest {
    @Test
    fun compositionHarness_appliesSnapshotChanges() =
        runTest(UnconfinedTestDispatcher()) {
            val value = mutableStateOf(1)
            val seen = mutableListOf<Int>()
            val initialApplied = CompletableDeferred<Unit>()
            val changedApplied = CompletableDeferred<Unit>()
            withNodeComposition(TestNode(), content = {
                val snapshot = value.value
                SideEffect {
                    seen += snapshot
                    if (snapshot == 1) initialApplied.complete(Unit)
                    if (snapshot == 2) changedApplied.complete(Unit)
                }
            }, afterSetContent = { frames ->
                frames.awaitApplied(initialApplied, "initial snapshot")
                Snapshot.withMutableSnapshot { value.value = 2 }
                frames.awaitApplied(changedApplied, "changed snapshot")
            })
            assertEquals(listOf(1, 2), seen)
        }

    @Test
    fun equalStores_replaceStateEventsDispatchAndCloseOwnership() =
        runTest(UnconfinedTestDispatcher()) {
            val first = EqualStore(1)
            val second = EqualStore(1)
            assertEquals(first, second)
            assertNotSame(first, second)
            second.backing.state.value = UiState.Ready(10)
            val current = mutableStateOf<Store<UiState, UiAction, UiEvent>>(first, referentialEqualityPolicy())
            val views = mutableListOf<ViewStore<UiState, UiAction, UiEvent>>()
            val handled = mutableListOf<Int>()
            val replacedApplied = CompletableDeferred<Unit>()
            val updatedApplied = CompletableDeferred<Unit>()
            val handledEvent = CompletableDeferred<Unit>()
            withNodeComposition(TestNode(), content = {
                val source = current.value
                val view = rememberViewStore(source, autoClose = true)
                views += view
                view.eventEffect<UiEvent.ValueChanged> {
                    handled += it.value
                    handledEvent.complete(Unit)
                }
                SideEffect { if (source === second) replacedApplied.complete(Unit) }
                OwnershipStateReader(view, UiState.Ready(12), updatedApplied)
            }, afterSetContent = { frames ->
                val original = views.last()
                assertEquals(1, first.backing.eventFlow.subscriptionCount.value)
                Snapshot.withMutableSnapshot { current.value = second }
                frames.awaitApplied(replacedApplied, "equal Store replacement")
                testScheduler.runCurrent()
                val replacement = views.last()
                replacement.dispatch(UiAction.Increment)
                assertEquals(emptyList(), first.backing.dispatchedActions)
                assertEquals(listOf<UiAction>(UiAction.Increment), second.backing.dispatchedActions)
                assertNotSame(original, replacement)
                assertEquals(UiState.Ready(10), replacement.state)
                assertEquals(1, first.backing.closeCount)
                assertEquals(0, second.backing.closeCount)
                assertEquals(0, first.backing.eventFlow.subscriptionCount.value)
                assertEquals(1, second.backing.eventFlow.subscriptionCount.value)
                first.backing.state.value = UiState.Ready(99)
                second.backing.state.value = UiState.Ready(12)
                second.backing.eventFlow.emit(UiEvent.ValueChanged(42))
                frames.awaitApplied(updatedApplied, "replacement Store state")
                frames.awaitApplied(handledEvent, "replacement Store received event")
                assertEquals(UiState.Ready(12), replacement.state)
                assertEquals(listOf(42), handled)
            })
            assertEquals(1, first.backing.closeCount)
            assertEquals(1, second.backing.closeCount)
            assertEquals(0, second.backing.eventFlow.subscriptionCount.value)
        }

    @Test
    fun factoryKeyChange_adoptsEqualButDistinctStore() =
        runTest(UnconfinedTestDispatcher()) {
            val first = EqualStore(1)
            val second = EqualStore(1)
            val key = mutableStateOf(0)
            val views = mutableListOf<ViewStore<UiState, UiAction, UiEvent>>()
            val originallyApplied = CompletableDeferred<Unit>()
            val replacedApplied = CompletableDeferred<Unit>()
            val updatedApplied = CompletableDeferred<Unit>()
            withNodeComposition(TestNode(), content = {
                val generation = key.value
                val view =
                    rememberViewStore(key = generation, autoClose = true) {
                        if (generation == 0) first else second
                    }
                views += view
                SideEffect {
                    if (generation == 0) originallyApplied.complete(Unit)
                    if (generation == 1) replacedApplied.complete(Unit)
                }
                OwnershipStateReader(view, UiState.Ready(2), updatedApplied)
            }, afterSetContent = { frames ->
                frames.awaitApplied(originallyApplied, "factory generation 0")
                val original = views.last()
                Snapshot.withMutableSnapshot { key.value = 1 }
                frames.awaitApplied(replacedApplied, "factory key replacement")
                assertNotSame(original, views.last())
                views.last().dispatch(UiAction.Increment)
                assertEquals(emptyList(), first.backing.dispatchedActions)
                assertEquals(listOf<UiAction>(UiAction.Increment), second.backing.dispatchedActions)
                assertEquals(1, first.backing.closeCount)
                assertEquals(0, second.backing.closeCount)
                val replacement = views.last()
                second.backing.state.value = UiState.Ready(2)
                frames.awaitApplied(updatedApplied, "factory Store state")
                assertSame(replacement, views.last())
                assertEquals(UiState.Ready(2), replacement.state)
            })
            assertEquals(1, first.backing.closeCount)
            assertEquals(1, second.backing.closeCount)
        }
}

// Separate restart scope: do not subscribe the owner of the ViewStore to its raw state.
@Composable
private fun OwnershipStateReader(
    view: ViewStore<UiState, UiAction, UiEvent>,
    expected: UiState,
    applied: CompletableDeferred<Unit>,
) {
    val value = view.state
    SideEffect { if (value == expected) applied.complete(Unit) }
}

// Value equality deliberately excludes the resource owned by this Store instance.
internal data class EqualStore(
    val id: Int,
) : Store<UiState, UiAction, UiEvent> {
    val backing = TestStore(UiState.Ready(1))
    override val state get() = backing.state
    override val event get() = backing.event
    override val currentState get() = backing.currentState

    override fun start() = backing.start()

    override fun dispatch(action: UiAction) = backing.dispatch(action)

    override fun observeState(observer: (UiState) -> Unit): AutoCloseable = backing.observeState(observer = observer)

    override fun observeEvent(observer: (UiEvent) -> Unit): AutoCloseable = backing.observeEvent(observer = observer)

    override suspend fun closeAndJoin() = close()

    override fun close() = backing.close()
}
