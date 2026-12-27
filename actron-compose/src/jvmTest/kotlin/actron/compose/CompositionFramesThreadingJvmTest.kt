package actron.compose

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertSame

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CompositionFramesThreadingJvmTest {
    @Test
    fun frameIsDrivenByTestSchedulerRatherThanNotifier() =
        runTest(UnconfinedTestDispatcher()) {
            val owner = checkNotNull(Thread.currentThread())
            val frames = CompositionFrames(testScheduler)
            val applied = CompletableDeferred<Unit>()
            val frameThread = CompletableDeferred<Thread>()
            val waiting =
                async(start = CoroutineStart.UNDISPATCHED) {
                    frames.awaitApplied(applied, "external frame")
                }
            testScheduler.runCurrent()
            // The platform may request a frame from a thread outside the test scheduler.
            val notifier =
                async(Dispatchers.Default) {
                    frames.clock.withFrameNanos {
                        frameThread.complete(Thread.currentThread())
                        applied.complete(Unit)
                    }
                }
            try {
                waiting.await()
                notifier.await()
                assertSame(owner, frameThread.await(), "frame execution must remain on the test scheduler owner, not inside platform callback")
            } finally {
                notifier.cancel()
                frames.close()
            }
        }
}
