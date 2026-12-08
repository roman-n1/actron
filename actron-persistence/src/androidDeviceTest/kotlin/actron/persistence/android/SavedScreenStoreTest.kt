package actron.persistence.android

import actron.core.Action
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.screenMachine
import actron.test.dispatchAndAwait
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

@RunWith(AndroidJUnit4::class)
class SavedScreenStoreTest {
    @Test
    fun marshalledActivityStateRestoresTheActiveNodeInANewViewModel() =
        runTest {
            val context = checkNotNull(InstrumentationRegistry.getInstrumentation().context)
            val intent = Intent(context, SavedScreenTestActivity::class.java)
            val scenario: ActivityScenario<SavedScreenTestActivity> =
                checkNotNull(ActivityScenario.launch<SavedScreenTestActivity>(intent))
            try {
                val original = scenario.readActivity { this }
                val before = scenario.readActivity { model() }
                before.store.dispatchAndAwait(ScreenAction.Show("Tokyo"))
                assertEquals(ScreenState.Result("Tokyo"), before.store.currentState.context)

                scenario.recreate()
                assertNotSame(original, scenario.readActivity { this })
                val after = scenario.readActivity { model() }
                assertNotSame(before, after)
                assertEquals(ScreenState.Result("Tokyo"), after.store.currentState.context)
                // Clear is accepted only in Result: this checks the restored active node, too.
                after.store.dispatchAndAwait(ScreenAction.Clear)
                assertEquals(ScreenState.Editing, after.store.currentState.context)
            } finally {
                scenario.close()
            }
        }
}

/** Only in the instrumentation APK. Restores into the real AndroidX saved-state owners. */
class SavedScreenTestActivity : ComponentActivity() {
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val restored = outState.parcelRoundTrip()
        outState.clear()
        outState.putAll(restored)
        // Recreation normally retains the ViewModel. Discard it after saving so the
        // next instance can only restore the machine from Android's saved Bundle.
        viewModelStore.clear()
    }

    internal fun model(): SavedScreenTestModel = ViewModelProvider(this)[SavedScreenTestModel::class.java]
}

private suspend fun <T : Any> ActivityScenario<SavedScreenTestActivity>.readActivity(read: SavedScreenTestActivity.() -> T): T {
    val result = CompletableDeferred<T>()
    onActivity { activity: SavedScreenTestActivity -> result.complete(activity.read()) }
    return result.await()
}

private fun Bundle.parcelRoundTrip(): Bundle {
    val written = Parcel.obtain()
    val read = Parcel.obtain()
    return try {
        writeToParcel(written, 0)
        val bytes = checkNotNull(written.marshall())
        read.unmarshall(bytes, 0, bytes.size)
        read.setDataPosition(0)
        checkNotNull(Bundle.CREATOR.createFromParcel(read)).apply {
            classLoader = SavedScreenTestActivity::class.java.classLoader
        }
    } finally {
        read.recycle()
        written.recycle()
    }
}

@Serializable
internal sealed interface ScreenState {
    @Serializable data object Editing : ScreenState

    @Serializable data class Result(
        val query: String,
    ) : ScreenState
}

internal sealed interface ScreenAction : Action {
    data class Show(
        val query: String,
    ) : ScreenAction

    data object Clear : ScreenAction
}

internal class SavedScreenTestModel(
    handle: SavedStateHandle,
) : ViewModel() {
    private val machine =
        screenMachine<ScreenState, ScreenAction, Nothing>(
            id = DefinitionId("saved-screen-test"),
            version = DefinitionVersion("1"),
            initial = ScreenState.Editing,
        ) {
            state<ScreenState.Editing> { on<ScreenAction.Show> { target { ScreenState.Result(it.query) } } }
            state<ScreenState.Result> { on<ScreenAction.Clear> { target { ScreenState.Editing } } }
        }

    val store = savedScreenStore(handle, "screen", machine, ScreenState.Editing)
}
