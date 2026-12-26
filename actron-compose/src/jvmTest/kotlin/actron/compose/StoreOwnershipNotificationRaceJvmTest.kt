package actron.compose

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StoreOwnershipNotificationRaceJvmTest {
    @Test
    fun framesWaitForCommitWhenAnotherThreadIsDeliveringSnapshotNotification() =
        runTest(UnconfinedTestDispatcher()) {
            val key = mutableStateOf(0)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            // Installed before the Recomposer. Another thread has consumed the pending global
            // changes, but cannot yet deliver them to the Recomposer's own apply observer.
            val observer =
                Snapshot.registerApplyObserver { changed, _ ->
                    if (changed.any { it === key }) {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS)) { "test apply observer was not released" }
                    }
                }
            val first = EqualStore(1)
            val second = EqualStore(1)
            val originalApplied = CompletableDeferred<ViewStore<UiState, UiAction, UiEvent>>()
            val replacementApplied = CompletableDeferred<ViewStore<UiState, UiAction, UiEvent>>()
            val writerDone = CompletableDeferred<Unit>()
            val writer = notificationWriter(key, writerDone)
            try {
                withNodeComposition(TestNode(), content = {
                    val generation = key.value
                    val view = rememberViewStore(generation, autoClose = true) { if (generation == 0) first else second }
                    SideEffect {
                        if (generation == 0) originalApplied.complete(view) else replacementApplied.complete(view)
                    }
                }, afterSetContent = { frames ->
                    val original = frames.awaitApplied(originalApplied, "initial Store")
                    writer.start()
                    assertTrue(entered.await(10, TimeUnit.SECONDS))
                    repeat(2) { frames() }
                    // Old fixed-frame synchronization reached the assertion too early here.
                    assertFalse(replacementApplied.isCompleted)
                    assertEquals(0, first.backing.closeCount)

                    val delivering =
                        async(Dispatchers.Default) {
                            release.countDown()
                            writerDone.await()
                        }
                    val replacement = frames.awaitApplied(replacementApplied, "applied replacement Store")
                    delivering.await()
                    assertNotSame(original, replacement)
                    replacement.dispatch(UiAction.Increment)
                    assertEquals(emptyList(), first.backing.dispatchedActions)
                    assertEquals(listOf<UiAction>(UiAction.Increment), second.backing.dispatchedActions)
                    assertEquals(1, first.backing.closeCount)
                    assertEquals(0, second.backing.closeCount)
                })
                assertEquals(1, first.backing.closeCount)
                assertEquals(1, second.backing.closeCount)
            } finally {
                release.countDown()
                writer.join(10_000)
                observer.dispose()
                assertFalse(writer.isAlive)
            }
        }

    private fun notificationWriter(
        key: MutableState<Int>,
        done: CompletableDeferred<Unit>,
    ): Thread =
        Thread {
            try {
                key.value = 1
                Snapshot.sendApplyNotifications()
                done.complete(Unit)
            } catch (failure: Throwable) {
                done.completeExceptionally(failure)
            }
        }
}
