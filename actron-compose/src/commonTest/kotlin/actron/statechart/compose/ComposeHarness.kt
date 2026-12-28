package actron.statechart.compose

import actron.compose.CompositionFrames
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withRunningRecomposer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext

/**
 * A composition without a UI, driven by the test's scheduler: a `Recomposer` on the test
 * dispatcher, frames sent by hand, an applier that draws nothing. What a `LaunchedEffect` does
 * is observable through the test dispatcher's queue: [pumpFrame] runs what is due, sends a
 * frame, runs what the frame scheduled.
 */
internal class ComposeHarness(
    private val recomposer: Recomposer,
    private val frames: CompositionFrames,
) {
    private sealed interface Phase {
        data object AwaitingContent : Phase

        data class Showing(
            val composition: Composition,
        ) : Phase

        data object Disposed : Phase
    }

    private var phase: Phase = Phase.AwaitingContent

    /** Disposes the current composition, if any, and composes [content] anew. */
    fun compose(content: @Composable () -> Unit) {
        if (phase is Phase.Showing) (phase as Phase.Showing).composition.dispose()
        phase = Phase.Showing(Composition(NoOpApplier(), recomposer).also { it.setContent(content) })
    }

    /** Recomposes the current composition with [content]: the same composition, new lambdas. */
    fun recompose(content: @Composable () -> Unit) {
        check(phase is Phase.Showing) { "compose first" }
        (phase as Phase.Showing).composition.setContent(content)
    }

    fun dispose() {
        if (phase is Phase.Showing) (phase as Phase.Showing).composition.dispose()
        phase = Phase.Disposed
    }

    fun pumpFrame() {
        frames()
    }

    suspend fun awaitApplied(
        applied: Deferred<Unit>,
        description: String,
    ) {
        frames.awaitApplied(applied, description)
    }
}

/** Runs [block] with a running recomposer on the test dispatcher; the composition is disposed after. */
internal suspend fun TestScope.withComposeHarness(block: suspend ComposeHarness.() -> Unit) {
    val frames = CompositionFrames(testScheduler)
    try {
        withContext(frames.context) {
            withRunningRecomposer { recomposer ->
                testScheduler.runCurrent()
                val applications = Snapshot.registerApplyObserver { _, _ -> frames.signalAppliedSnapshot() }
                val harness = ComposeHarness(recomposer, frames)
                try {
                    harness.block()
                } finally {
                    harness.dispose()
                    applications.dispose()
                    harness.pumpFrame()
                }
            }
        }
    } finally {
        frames.close()
    }
}

private class NoOpApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(
        index: Int,
        instance: Unit,
    ) = Unit

    override fun insertBottomUp(
        index: Int,
        instance: Unit,
    ) = Unit

    override fun move(
        from: Int,
        to: Int,
        count: Int,
    ) = Unit

    override fun remove(
        index: Int,
        count: Int,
    ) = Unit

    override fun onClear() = Unit
}
