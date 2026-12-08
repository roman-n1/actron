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
            val intent = Intent(InstrumentationRegistry.getInstrumentation().context, SavedScreenTestActivity::class.java)
            val (before, snapshot) =
                ActivityScenario.launch<SavedScreenTestActivity>(intent).use { first ->
                    val model = first.readActivity { model() }
                    model.store.dispatchAndAwait(ScreenAction.Show("Tokyo"))
                    assertEquals(ScreenState.Result("Tokyo"), model.store.currentState.context)
                    model to first.readActivity { saveMarshalledState() }
                }

            // Launch a separate Activity rather than recreate(), which can retain the ViewModel.
            val restoreIntent = Intent(intent).putExtra(SAVED_ACTIVITY_STATE, snapshot)
            ActivityScenario.launch<SavedScreenTestActivity>(restoreIntent).use { second ->
                val after = second.readActivity { model() }
                assertNotSame(before, after)
                assertEquals(ScreenState.Result("Tokyo"), after.store.currentState.context)
                // Clear is accepted only in Result: this checks the restored active node, too.
                after.store.dispatchAndAwait(ScreenAction.Clear)
                assertEquals(ScreenState.Editing, after.store.currentState.context)
            }
        }
}

/** Only in the instrumentation APK. Restores into the real AndroidX saved-state owners. */
class SavedScreenTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val restored = savedInstanceState ?: intent.getByteArrayExtra(SAVED_ACTIVITY_STATE)?.let(::unmarshalState)
        super.onCreate(restored)
    }

    internal fun model(): SavedScreenTestModel = ViewModelProvider(this)[SavedScreenTestModel::class.java]

    private fun unmarshalState(bytes: ByteArray): Bundle {
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            checkNotNull(Bundle.CREATOR.createFromParcel(parcel)).apply {
                classLoader = SavedScreenTestActivity::class.java.classLoader
            }
        } finally {
            parcel.recycle()
        }
    }
}

private const val SAVED_ACTIVITY_STATE = "actron.persistence.test.savedActivityState"

private suspend fun <T> ActivityScenario<SavedScreenTestActivity>.readActivity(read: SavedScreenTestActivity.() -> T): T {
    val result = CompletableDeferred<T>()
    onActivity { result.complete(it.read()) }
    return result.await()
}

private fun SavedScreenTestActivity.saveMarshalledState(): ByteArray {
    val state = Bundle()
    InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(this, state)
    val parcel = Parcel.obtain()
    return try {
        state.writeToParcel(parcel, 0)
        checkNotNull(parcel.marshall())
    } finally {
        parcel.recycle()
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
