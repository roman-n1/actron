package actron.example.weather.app.debug

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosSimulatorRecordingShareTest {
    @Test
    fun cancelledCallerDoesNotStartNativeWrite() =
        runTest {
            val writer = PendingNativeWriter()
            val task =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    cancel()
                    writer.writeConfirmed("fixture", byteArrayOf(1))
                }
            task.join()
            assertTrue(task.isCancelled)
            assertEquals(0, writer.starts)
            assertEquals(0, writer.cancels)
        }

    @Test
    fun activeWriteIsCancelledOnceAndIgnoresLateCallbacks() =
        runTest {
            val writer = PendingNativeWriter()
            var returned = false
            val task =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    writer.writeConfirmed("fixture", byteArrayOf(1))
                    returned = true
                }
            assertEquals(1, writer.starts)
            task.cancelAndJoin()
            writer.finishThenFail()
            assertTrue(task.isCancelled)
            assertEquals(1, writer.cancels)
            assertFalse(returned)
        }

    @Test
    fun firstCompletionWinsWithoutCancellingAnAlreadyFinishedWrite() =
        runTest {
            val writer = PendingNativeWriter()
            val task =
                async(start = CoroutineStart.UNDISPATCHED) {
                    writer.writeConfirmed("fixture", byteArrayOf(1))
                }
            writer.finishThenFail()
            assertEquals(WeatherShareDelivery.Written, task.await())
            assertEquals(0, writer.cancels)
        }
}

private class PendingNativeWriter : IosSimulatorRecordingShare {
    var starts = 0
        private set
    var cancels = 0
        private set
    private var successful: () -> Unit = {}
    private var failed: () -> Unit = {}

    override fun write(
        pairingCode: String,
        frozenRecording: ByteArray,
        written: () -> Unit,
        unavailable: () -> Unit,
    ): () -> Unit {
        starts++
        successful = written
        failed = unavailable
        return { cancels++ }
    }

    fun finishThenFail() {
        successful()
        failed()
    }
}
