package actron.compose

import actron.core.Action
import actron.core.Event
import actron.core.State
import actron.core.Store
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposeNode
import androidx.compose.runtime.Composition
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withRunningRecomposer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

internal suspend fun TestScope.withComposition(
    content: @Composable () -> Unit,
    afterSetContent: suspend () -> Unit = {},
) {
    withNodeComposition(TestNode(), content) { afterSetContent() }
}

/** Drives pending frames, or waits for a new frame request or a composition's committed SideEffect. */
internal class CompositionFrames(
    private val scheduler: TestCoroutineScheduler,
) {
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    val clock = BroadcastFrameClock { wakeups.trySend(Unit) }
    private val dispatcher = StandardTestDispatcher(scheduler)
    val context = dispatcher + clock
    private var frameTimeNanos = 0L

    fun close() {
        wakeups.close()
    }

    fun signalAppliedSnapshot() {
        wakeups.trySend(Unit)
    }

    operator fun invoke() {
        scheduler.runCurrent()
        Snapshot.sendApplyNotifications()
        frameTimeNanos += 16_000_000L
        clock.sendFrame(frameTimeNanos)
        scheduler.runCurrent()
    }

    /**
     * A fixed number of frames cannot prove recomposition: another thread may be delivering
     * the snapshot notifications. Await the test's committed SideEffect instead, driving only
     * requested frames. The frame budget bounds a broken endlessly requesting composition;
     * the real deadline also permits notifications from the platform outside the test scheduler.
     * Frame requests and snapshot observers may signal synchronously on another thread;
     * a queued test dispatcher never drives a frame inside those callbacks.
     */
    suspend fun <T : Any> awaitApplied(
        applied: Deferred<T>,
        description: String,
    ): T =
        withContext(dispatcher) {
            // Headless tests must also wake on state writes before a frame has been requested.
            val writes = Snapshot.registerGlobalWriteObserver { wakeups.trySend(Unit) }
            val deadline = async(Dispatchers.Default) { delay(5.seconds) }
            var frames = 0
            try {
                while (!applied.isCompleted) {
                    scheduler.runCurrent()
                    Snapshot.sendApplyNotifications()
                    scheduler.runCurrent()
                    if (applied.isCompleted) break
                    check(!deadline.isCompleted) { "Timed out awaiting $description after $frames requested frames" }
                    if (clock.hasAwaiters) {
                        check(frames < 32) { "Exceeded frame budget awaiting $description" }
                        frames++
                        invoke()
                    } else {
                        select<Unit> {
                            applied.onAwait {}
                            wakeups.onReceive {}
                            deadline.onAwait { error("Timed out awaiting $description after $frames requested frames") }
                        }
                    }
                }
                applied.await()
            } finally {
                writes.dispose()
                deadline.cancel()
            }
        }
}

internal suspend fun TestScope.withNodeComposition(
    root: TestNode,
    content: @Composable () -> Unit,
    afterSetContent: suspend (pumpFrame: CompositionFrames) -> Unit = {},
) {
    val frames = CompositionFrames(testScheduler)
    try {
        withContext(frames.context) {
            withRunningRecomposer { recomposer ->
                // Start the queued recomposer before composing; its startup invalidation
                // must not be mistaken for a state-driven recomposition.
                testScheduler.runCurrent()
                // Registered before any tested writes, after the recomposer attaches its observer.
                val applications = Snapshot.registerApplyObserver { _, _ -> frames.signalAppliedSnapshot() }
                val composition = Composition(TestApplier(root), recomposer)
                try {
                    composition.setContent(content)
                    repeat(2) { frames() }

                    afterSetContent(frames)
                    repeat(2) { frames() }
                } finally {
                    composition.dispose()
                    applications.dispose()
                    frames()
                }
            }
        }
    } finally {
        frames.close()
    }
}

internal sealed interface UiState : State {
    data object Loading : UiState

    data object Busy : UiState

    data class Ready(
        val value: Int,
    ) : UiState
}

internal sealed interface UiAction : Action {
    data object Increment : UiAction
}

internal sealed interface UiEvent : Event {
    data object Reset : UiEvent

    data class ValueChanged(
        val value: Int,
    ) : UiEvent
}

internal class TestStore(
    initialState: UiState,
) : Store<UiState, UiAction, UiEvent> {
    override val state = MutableStateFlow(initialState)
    internal val eventFlow = MutableSharedFlow<UiEvent>()
    override val event: Flow<UiEvent> = eventFlow
    override val currentState: UiState get() = state.value

    val dispatchedActions = mutableListOf<UiAction>()
    var closeCount: Int = 0
        private set

    override fun start() = Unit

    override fun dispatch(action: UiAction) {
        dispatchedActions += action
    }

    override fun observeState(observer: (UiState) -> Unit): AutoCloseable = AutoCloseable {}

    override fun observeEvent(observer: (UiEvent) -> Unit): AutoCloseable = AutoCloseable {}

    override suspend fun closeAndJoin() = close()

    override fun close() {
        closeCount++
    }
}

@Composable
internal fun BucketReader(
    viewStore: ViewStore<UiState, UiAction, UiEvent>,
    log: MutableList<Int>,
    onApplied: (Int) -> Unit,
) {
    val bucket = viewStore.select { (it as UiState.Ready).value / 10 }
    log += bucket
    SideEffect { onApplied(bucket) }
}

@Composable
internal fun StateNode(state: UiState) {
    ComposeNode<TestNode, TestApplier>(
        factory = { TestNode() },
        update = {
            set(state) {
                this.state = it
            }
        },
    )
}

internal class TestNode {
    val children = mutableListOf<TestNode>()
    val renderHistory = mutableListOf<UiState>()
    var state: UiState
        get() = renderHistory.last()
        set(value) {
            renderHistory += value
        }

    val singleChild: TestNode
        get() = children.single()
}

internal class TestApplier(
    root: TestNode,
) : AbstractApplier<TestNode>(root) {
    override fun insertTopDown(
        index: Int,
        instance: TestNode,
    ) = Unit

    override fun insertBottomUp(
        index: Int,
        instance: TestNode,
    ) {
        current.children.add(index, instance)
    }

    override fun move(
        from: Int,
        to: Int,
        count: Int,
    ) {
        val children = current.children
        val moved = children.subList(from, from + count).toList()
        repeat(count) {
            children.removeAt(from)
        }
        children.addAll(if (to > from) to - count else to, moved)
    }

    override fun remove(
        index: Int,
        count: Int,
    ) {
        repeat(count) {
            current.children.removeAt(index)
        }
    }

    override fun onClear() {
        root.children.clear()
    }
}
