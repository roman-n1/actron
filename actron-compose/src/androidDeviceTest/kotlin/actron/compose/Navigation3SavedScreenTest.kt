package actron.compose

import actron.core.Action
import actron.persistence.android.savedScreenStore
import actron.statechart.machine.Admission
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.screenMachine
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.Serializable
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** Real optional Android Navigation 3 host; no production navigation dependency. */
@RunWith(AndroidJUnit4::class)
class Navigation3SavedScreenTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun configurationRecreationRetainsTwoDistinctEntryOwnersAndPopClosesOnlyOne() {
        val scenario = launch(RestoreMode.RetainOwners)
        try {
            val left = model("left")
            edit(left, "left-edited")
            pushRight()
            val right = model("right")
            assertNotSame(left, right)
            edit(right, "right-edited")
            scenario.recreate()
            compose.onNodeWithTag("argument").assertTextEquals("Kyoto")
            compose.onNodeWithTag("value").assertTextEquals("right-edited")
            assertSame(right, model("right"))
            assertEquals(0, left.clears.get())
            assertEquals(0, right.clears.get())
            popRight()
            assertSame(left, model("left"))
            assertPopClosesOnly(right, left)
            clear(left, "Tokyo")
        } finally {
            scenario.close()
        }
        assertEquals(1, modelAfterClose("left").clears.get())
    }

    @Test
    fun marshalledActivityStateRestoresStackArgumentsAndSnapshotsIntoNewEntryOwners() {
        val scenario = launch(RestoreMode.ParcelNewOwners)
        try {
            val left = model("left")
            edit(left, "left-edited")
            pushRight()
            val right = model("right")
            edit(right, "right-edited")
            scenario.recreate()
            compose.onNodeWithTag("argument").assertTextEquals("Kyoto")
            compose.onNodeWithTag("value").assertTextEquals("right-edited")
            val restoredRight = model("right")
            assertNotSame(right, restoredRight)
            assertEquals(1, right.clears.get())
            assertEquals(1, left.clears.get())
            popRight()
            val restoredLeft = model("left")
            assertNotSame(left, restoredLeft)
            assertPopClosesOnly(restoredRight, restoredLeft)
            // Clear is legal only in the restored Edited node.
            clear(restoredLeft, "Tokyo")
        } finally {
            scenario.close()
        }
        assertEquals(1, modelAfterClose("left").clears.get())
    }

    private fun launch(mode: RestoreMode): ActivityScenario<Navigation3TestActivity> {
        NavigationWitness.fixture = NavigationFixture(mode)
        val context = checkNotNull(InstrumentationRegistry.getInstrumentation().context)
        val scenario: ActivityScenario<Navigation3TestActivity> = checkNotNull(ActivityScenario.launch<Navigation3TestActivity>(Intent(context, Navigation3TestActivity::class.java)))
        compose.onNodeWithTag("argument").assertTextEquals("Tokyo")
        return scenario
    }

    private fun model(instance: String): NavigationScreenModel = compose.runOnIdle { NavigationWitness.fixture.models.getValue(instance) }

    // ActivityScenario.close synchronously tears down the Activity and its owners.
    private fun modelAfterClose(instance: String): NavigationScreenModel = NavigationWitness.fixture.models.getValue(instance)

    private fun edit(
        model: NavigationScreenModel,
        value: String,
    ) {
        compose.onNodeWithTag("edit").performClick()
        compose.waitUntil(10_000) { model.store.currentState.context == NavigationScreen.Edited(value) }
        compose.onNodeWithTag("value").assertTextEquals(value)
    }

    private fun clear(
        model: NavigationScreenModel,
        argument: String,
    ) {
        compose.onNodeWithTag("clear").performClick()
        compose.waitUntil(10_000) { model.store.currentState.context == NavigationScreen.Editing(argument) }
        compose.onNodeWithTag("value").assertTextEquals(argument)
    }

    private fun pushRight() {
        compose.onNodeWithTag("open").performClick()
        compose.onNodeWithTag("argument").assertTextEquals("Kyoto")
        compose.onNodeWithTag("value").assertTextEquals("Kyoto")
    }

    private fun popRight() {
        compose.onNodeWithTag("pop").performClick()
        compose.onNodeWithTag("argument").assertTextEquals("Tokyo")
        compose.onNodeWithTag("value").assertTextEquals("left-edited")
    }

    private fun assertPopClosesOnly(
        removed: NavigationScreenModel,
        remaining: NavigationScreenModel,
    ) {
        compose.waitUntil(10_000) { removed.clears.get() == 1 }
        assertEquals(1, removed.clears.get())
        assertEquals(0, remaining.clears.get())
        assertEquals(Admission.Closed, removed.store.admit(NavigationInput.Clear))
    }
}

/** Test APK only. The fresh-owner case is a saved-state simulation, not process death. */
class Navigation3TestActivity : ComponentActivity() {
    init {
        addOnContextAvailableListener { setContent { NavigationWitness.fixture.Content() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (NavigationWitness.fixture.restoreMode == RestoreMode.ParcelNewOwners) {
            val restored = outState.parcelRoundTrip()
            outState.clear()
            outState.putAll(restored)
            // Force all old entry owners to disappear after their real Android state was saved.
            viewModelStore.clear()
        }
    }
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
            classLoader = Navigation3TestActivity::class.java.classLoader
        }
    } finally {
        read.recycle()
        written.recycle()
    }
}

private enum class RestoreMode { RetainOwners, ParcelNewOwners }

private object NavigationWitness {
    var fixture = NavigationFixture(RestoreMode.RetainOwners)
}

@Serializable
private data class NavigationScreenKey(
    val instance: String,
    val argument: String,
) : NavKey

private class NavigationFixture(
    val restoreMode: RestoreMode,
) {
    val models = mutableMapOf<String, NavigationScreenModel>()

    @Composable
    fun Content() {
        val backStack = rememberNavBackStack(NavigationScreenKey("left", "Tokyo"))
        NavDisplay(
            backStack = backStack,
            onBack = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) },
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
            entryProvider =
                entryProvider {
                    entry<NavigationScreenKey>(clazzContentKey = { it.instance }) { key ->
                        val model = viewModel<NavigationScreenModel> { NavigationScreenModel(createSavedStateHandle(), key.argument) }
                        SideEffect { models[key.instance] = model }
                        val snapshot by model.store.state.collectAsState()
                        Column(Modifier.safeDrawingPadding().padding(24.dp)) {
                            BasicText(key.argument, Modifier.testTag("argument"))
                            BasicText(snapshot.context.text, Modifier.testTag("value"))
                            BasicText("Edit", Modifier.testTag("edit").clickable { model.store.dispatch(NavigationInput.Edit("${key.instance}-edited")) }.padding(16.dp))
                            BasicText("Clear", Modifier.testTag("clear").clickable { model.store.dispatch(NavigationInput.Clear) }.padding(16.dp))
                            if (key.instance == "left") {
                                BasicText("Open", Modifier.testTag("open").clickable { backStack.add(NavigationScreenKey("right", "Kyoto")) }.padding(16.dp))
                            } else {
                                BasicText("Pop", Modifier.testTag("pop").clickable { backStack.removeAt(backStack.lastIndex) }.padding(16.dp))
                            }
                        }
                    }
                },
        )
    }
}

@Serializable
private sealed interface NavigationScreen {
    val text: String

    @Serializable data class Editing(
        override val text: String,
    ) : NavigationScreen

    @Serializable data class Edited(
        override val text: String,
    ) : NavigationScreen
}

private sealed interface NavigationInput : Action {
    data class Edit(
        val text: String,
    ) : NavigationInput

    data object Clear : NavigationInput
}

private class NavigationScreenModel(
    handle: SavedStateHandle,
    argument: String,
) : ViewModel() {
    private val initial = NavigationScreen.Editing(argument)
    private val machine =
        screenMachine<NavigationScreen, NavigationInput, Nothing>(
            DefinitionId("navigation3-screen"),
            DefinitionVersion("1"),
            initial,
        ) {
            state<NavigationScreen.Editing> { on<NavigationInput.Edit> { target { NavigationScreen.Edited(it.text) } } }
            state<NavigationScreen.Edited> { on<NavigationInput.Clear> { target { NavigationScreen.Editing(argument) } } }
        }
    val store = savedScreenStore(handle, "screen", machine, initial)
    val clears = AtomicInteger()

    override fun onCleared() {
        clears.incrementAndGet()
    }
}
