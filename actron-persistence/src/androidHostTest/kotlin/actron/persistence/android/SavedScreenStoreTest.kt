package actron.persistence.android

import actron.core.Action
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.screenMachine
import actron.test.dispatchAndAwait
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.Serializable
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class SavedScreenStoreTest {
    @Test
    fun marshalledActivityStateRestoresTheActiveNodeInANewViewModel() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val first: ActivityController<SavedScreenTestActivity> =
                    checkNotNull(Robolectric.buildActivity(SavedScreenTestActivity::class.java).setup())
                val before = checkNotNull(first.get()).model()
                before.store.dispatchAndAwait(ScreenAction.Show("Tokyo"))
                assertEquals(ScreenState.Result("Tokyo"), before.store.currentState.context)

                val bundle = Bundle()
                first
                    .pause()
                    .stop()
                    .saveInstanceState(bundle)
                    .destroy()
                val parcel = Parcel.obtain()
                val restored =
                    try {
                        bundle.writeToParcel(parcel, 0)
                        parcel.setDataPosition(0)
                        checkNotNull(Bundle.CREATOR.createFromParcel(parcel))
                    } finally {
                        parcel.recycle()
                    }

                val second: ActivityController<SavedScreenTestActivity> =
                    checkNotNull(Robolectric.buildActivity(SavedScreenTestActivity::class.java).setup(restored))
                try {
                    val after = checkNotNull(second.get()).model()
                    assertNotSame(before, after)
                    assertEquals(ScreenState.Result("Tokyo"), after.store.currentState.context)
                    // This action is accepted only in Result. Data alone cannot make it pass.
                    after.store.dispatchAndAwait(ScreenAction.Clear)
                    assertEquals(ScreenState.Editing, after.store.currentState.context)
                } finally {
                    second.pause().stop().destroy()
                }
            } finally {
                Dispatchers.resetMain()
            }
        }
}

class SavedScreenTestActivity : ComponentActivity() {
    internal fun model(): SavedScreenTestModel = ViewModelProvider(this)[SavedScreenTestModel::class.java]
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
