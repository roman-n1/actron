package actron.developer.inspector.android

import actron.developer.inspector.ConsumerAction
import actron.developer.inspector.ConsumerState
import actron.developer.inspector.ConsumerSwitchStore
import actron.developer.inspector.ConsumerWorkAction
import actron.developer.inspector.ConsumerWorkControl
import actron.developer.inspector.ConsumerWorkStore
import actron.developer.inspector.consumerDefinition
import actron.developer.inspector.consumerWorkDefinition
import actron.developer.inspector.createConsumerSwitchStore
import actron.developer.inspector.createConsumerWorkStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Same three application machines and factories, no developer registry or listener. */
class PlainConsumerActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val definition = consumerDefinition()
    private val first = createConsumerSwitchStore(definition, "ordinary-first", scope)
    private val second = createConsumerSwitchStore(definition, "ordinary-second", scope)
    private val control = ConsumerWorkControl()
    private val third = createConsumerWorkStore(consumerWorkDefinition(), control, scope)

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    first.start()
                    second.start()
                    third.start()
                    setContent { MaterialTheme { PlainScreen(first, second, third, control) } }
                }
            },
        )
    }

    override fun onDestroy() {
        first.close()
        second.close()
        third.close()
        scope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun PlainScreen(
    first: ConsumerSwitchStore,
    second: ConsumerSwitchStore,
    third: ConsumerWorkStore,
    control: ConsumerWorkControl,
) {
    val a by first.state.collectAsState()
    val b by second.state.collectAsState()
    val c by third.state.collectAsState()
    val thirdPhase = c.configuration.active.joinToString { it.value }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
        Text("Actron ordinary consumer")
        Text("First ${plainStateName(a.context)}")
        Text("Second ${plainStateName(b.context)}")
        Text("Third $thirdPhase")
        Button(onClick = { first.dispatch(ConsumerAction.Toggle) }) { Text("Toggle first") }
        Button(onClick = { second.dispatch(ConsumerAction.Toggle) }) { Text("Toggle second") }
        when (thirdPhase) {
            "Idle" -> Button(onClick = { third.dispatch(ConsumerWorkAction.Load) }) { Text("Start work") }
            "Loading" -> Button(onClick = control::finish) { Text("Finish work") }
            else -> Unit
        }
    }
}

private fun plainStateName(state: ConsumerState): String =
    when (state) {
        is ConsumerState.Off -> "Off"
        is ConsumerState.On -> "On"
    }
