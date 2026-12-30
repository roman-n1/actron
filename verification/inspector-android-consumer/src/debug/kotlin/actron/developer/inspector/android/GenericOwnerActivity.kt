package actron.developer.inspector.android

import actron.developer.inspector.CONSUMER_FIRST
import actron.developer.inspector.ConsumerState
import actron.developer.inspector.FrozenStructuralSelection
import actron.developer.inspector.MetadataGroupWire
import actron.developer.inspector.ProtectedConsumerSession
import actron.developer.inspector.RegisteredConsumerApplication
import actron.developer.inspector.SelectedReadIdentity
import actron.developer.inspector.loadSelectedReadIdentity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Debug-only, independent of Weather; no commands or identity paths are accepted from intents. */
class GenericOwnerActivity : ComponentActivity() {
    private val controller by lazy { GenericOwnerController(File(filesDir, "selected-identity")) }

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    controller.start()
                    setContent { MaterialTheme { OwnerScreen(controller) } }
                }
            },
        )
    }

    override fun onStop() {
        controller.close()
        finish()
        super.onStop()
    }
}

@Composable
private fun OwnerScreen(controller: GenericOwnerController) {
    val owner by controller.status.collectAsState()
    val first by controller.application.first.state
        .collectAsState()
    val second by controller.application.second.state
        .collectAsState()
    val third by controller.application.work.state
        .collectAsState()
    val thirdPhase = third.configuration.active.joinToString { it.value }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
        Text("Actron generic Inspector owner")
        Text("First ${stateName(first.context)}")
        Text("Second ${stateName(second.context)}")
        Text("Third $thirdPhase")
        when (val current = owner) {
            OwnerView.Starting -> {
                Text("Starting")
            }

            OwnerView.Ready -> {
                Text("Ready")
                Button(onClick = controller::listen) { Text("Open local listener") }
            }

            OwnerView.Opening -> {
                Text("Opening listener")
            }

            is OwnerView.Listening -> {
                Text("Port ${current.port}")
            }

            is OwnerView.Pending -> {
                Text("Allow this viewer?")
                Button(onClick = { controller.grant(current.token) }) { Text("Allow viewer") }
                Button(onClick = { controller.deny(current.token) }) { Text("Deny viewer") }
            }

            OwnerView.Granting -> {
                Text("Granting")
            }

            is OwnerView.Following -> {
                Text("Viewer approved")
                when (current.firstAccess) {
                    FirstAccess.Live -> Button(onClick = controller::revokeFirst) { Text("Revoke first") }
                    FirstAccess.Revoked -> Text("First revoked")
                }
                Button(onClick = controller::toggleFirst) { Text("Toggle first") }
                Button(onClick = controller::toggleSecond) { Text("Toggle second") }
                when (thirdPhase) {
                    "Idle" -> Button(onClick = controller::startWork) { Text("Start work") }
                    "Loading" -> Button(onClick = controller::finishWork) { Text("Finish work") }
                    else -> Unit
                }
                Button(onClick = controller::end) { Text("End session") }
            }

            is OwnerView.Updating -> {
                Text("Updating")
            }

            OwnerView.Disconnected -> {
                Text("Viewer disconnected")
                Button(onClick = controller::end) { Text("End session") }
            }

            OwnerView.Ending -> {
                Text("Closing session")
            }

            OwnerView.Failed -> {
                Text("Fixture unavailable")
            }

            OwnerView.Closed -> {
                Text("Owner closed")
            }
        }
    }
}

private fun stateName(state: ConsumerState): String =
    when (state) {
        is ConsumerState.Off -> "Off"
        is ConsumerState.On -> "On"
    }

private enum class FirstAccess { Live, Revoked }

private sealed interface OwnerView {
    data object Starting : OwnerView

    data object Ready : OwnerView

    data object Opening : OwnerView

    data class Listening(
        val port: Int,
    ) : OwnerView

    data class Pending(
        val token: String,
    ) : OwnerView

    data object Granting : OwnerView

    data class Following(
        val firstAccess: FirstAccess,
    ) : OwnerView

    data class Updating(
        val previous: Following,
    ) : OwnerView

    data object Disconnected : OwnerView

    data object Ending : OwnerView

    data object Failed : OwnerView

    data object Closed : OwnerView
}

/** Only local UI commands own the application Stores. Session/socket callbacks return to Main. */
private class GenericOwnerController(
    private val folder: File,
) {
    private val commands = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val application = RegisteredConsumerApplication(storeScope, "PRIVATE-ANDROID")
    private val view = MutableStateFlow<OwnerView>(OwnerView.Starting)
    val status = view.asStateFlow()
    private var identity: Identity = Identity.Unloaded
    private var slot: Slot = Slot.Empty

    fun start() {
        commands.launch {
            try {
                val selection = application.start()
                if (slot == Slot.Closed) return@launch
                val loaded =
                    withContext(Dispatchers.IO) {
                        val selected = loadIdentity()
                        File(requireNotNull(folder.parentFile), "vocabulary.json").writeText(MetadataGroupWire.vocabulary(selection.vocabulary()).toString())
                        selected
                    }
                if (slot == Slot.Closed) return@launch
                identity = Identity.Loaded(loaded, selection)
                if (slot != Slot.Closed) view.value = OwnerView.Ready
            } catch (_: Exception) {
                if (slot != Slot.Closed) view.value = OwnerView.Failed
            }
        }
    }

    fun listen() {
        val loaded = identity
        if (slot != Slot.Empty || view.value != OwnerView.Ready || loaded !is Identity.Loaded) return
        val generation = Generation()
        slot = Slot.Opening(generation)
        view.value = OwnerView.Opening
        commands.launch {
            try {
                val session =
                    withContext(Dispatchers.IO) {
                        ProtectedConsumerSession(
                            loaded.value.freshContext(),
                            loaded.selection::grant,
                            onPending = { token -> commands.launch { pending(generation, token) } },
                            onFinished = { commands.launch { disconnected(generation) } },
                        )
                    }
                val current = slot
                if (current is Slot.Opening && current.generation === generation) {
                    slot = Slot.Active(generation, session)
                    view.value = OwnerView.Listening(session.port)
                } else {
                    withContext(Dispatchers.IO) { session.close() }
                    if (slot == Slot.Closed) commands.cancel()
                }
            } catch (_: Exception) {
                if (slot != Slot.Closed) {
                    slot = Slot.Empty
                    view.value = OwnerView.Failed
                } else {
                    commands.cancel()
                }
            }
        }
    }

    private fun pending(
        generation: Generation,
        token: String,
    ) {
        val current = slot
        if (current is Slot.Active && current.generation === generation) view.value = OwnerView.Pending(token)
    }

    private fun disconnected(generation: Generation) {
        val current = slot
        if (current is Slot.Active && current.generation === generation) view.value = OwnerView.Disconnected
    }

    fun grant(token: String) {
        val current = slot
        val pending = view.value
        if (current !is Slot.Active || pending !is OwnerView.Pending || pending.token != token) return
        view.value = OwnerView.Granting
        commands.launch {
            try {
                val allowed = withContext(Dispatchers.IO) { current.session.grant(token) }
                if (slot === current && view.value == OwnerView.Granting) {
                    view.value = if (allowed) OwnerView.Following(FirstAccess.Live) else OwnerView.Disconnected
                }
            } catch (_: Exception) {
                if (slot === current) view.value = OwnerView.Disconnected
            }
        }
    }

    fun deny(token: String) {
        val current = slot
        val pending = view.value
        if (current is Slot.Active && pending is OwnerView.Pending && pending.token == token) {
            current.session.deny(token)
            view.value = OwnerView.Disconnected
        }
    }

    fun toggleFirst() = update(application::toggleFirst)

    fun toggleSecond() = update(application::toggleSecond)

    fun startWork() = update(application::startWork)

    fun finishWork() = update(application::finishWork)

    private fun update(operation: suspend () -> Unit) {
        val current = slot
        val following = view.value
        if (current !is Slot.Active || following !is OwnerView.Following) return
        val busy = OwnerView.Updating(following)
        view.value = busy
        commands.launch {
            try {
                operation()
                if (slot === current && view.value === busy) view.value = following
            } catch (_: Exception) {
                if (slot === current) view.value = OwnerView.Disconnected
            }
        }
    }

    fun revokeFirst() {
        val current = slot
        val following = view.value
        if (current is Slot.Active && following is OwnerView.Following && following.firstAccess == FirstAccess.Live) {
            current.session.revoke(CONSUMER_FIRST)
            view.value = OwnerView.Following(FirstAccess.Revoked)
        }
    }

    fun end() {
        val current = slot
        if (current !is Slot.Active) return
        slot = Slot.Ending
        view.value = OwnerView.Ending
        current.session.revokeAll()
        commands.launch {
            try {
                val joined = joinSession(current.session)
                if (slot == Slot.Ending) {
                    slot = Slot.Empty
                    view.value = if (joined) OwnerView.Ready else OwnerView.Failed
                }
            } finally {
                if (slot == Slot.Closed) commands.cancel()
            }
        }
    }

    fun close() {
        val current = slot
        if (current == Slot.Closed) return
        slot = Slot.Closed
        view.value = OwnerView.Closed
        if (current is Slot.Active) current.session.revokeAll()
        application.close()
        storeScope.cancel()
        when (current) {
            is Slot.Active -> {
                commands.launch {
                    try {
                        joinSession(current.session)
                    } finally {
                        commands.cancel()
                    }
                }
            }

            is Slot.Opening, Slot.Ending -> {
                Unit
            }

            // The in-flight creation/cleanup owns its session.
            else -> {
                commands.cancel()
            }
        }
    }

    // A genuine worker acquisition failure remains exceptional in the session; the local
    // UI reports failure rather than crashing Main or leaving the owner in Ending.
    private suspend fun joinSession(session: ProtectedConsumerSession): Boolean =
        try {
            withContext(Dispatchers.IO) { session.close() }
            true
        } catch (_: Exception) {
            false
        }

    private fun loadIdentity(): SelectedReadIdentity {
        val own = File(folder, "server.p12")
        val password = File(folder, "password")
        val peer = File(folder, "client.crt")
        val loaded = loadSelectedReadIdentity(own, password, peer)
        check(own.delete())
        check(password.delete())
        check(peer.delete())
        return loaded
    }

    private class Generation

    private sealed interface Identity {
        data object Unloaded : Identity

        data class Loaded(
            val value: SelectedReadIdentity,
            val selection: FrozenStructuralSelection,
        ) : Identity
    }

    private sealed interface Slot {
        data object Empty : Slot

        data class Opening(
            val generation: Generation,
        ) : Slot

        data class Active(
            val generation: Generation,
            val session: ProtectedConsumerSession,
        ) : Slot

        data object Ending : Slot

        data object Closed : Slot
    }
}
