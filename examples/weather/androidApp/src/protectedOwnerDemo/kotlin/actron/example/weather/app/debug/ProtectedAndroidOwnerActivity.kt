package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchState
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
import java.io.File

/** Explicit opt-in developer entry; no intent parameters or automatic connection. */
class ProtectedAndroidOwnerActivity : ComponentActivity() {
    private val session by lazy { ProtectedAndroidOwnerSession(File(filesDir, "actron-protected-owner")) }

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    session.start()
                    setContent { MaterialTheme { OwnerScreen(session, ::finish) } }
                }
            },
        )
    }

    override fun onStop() {
        session.close()
        finish()
        super.onStop()
    }
}

@Composable
private fun OwnerScreen(
    session: ProtectedAndroidOwnerSession,
    stop: () -> Unit,
) {
    val status by session.consent.status.collectAsState()
    val requests by session.requests.collectAsState()
    val snapshot by session.state.collectAsState()
    val message by session.message.collectAsState()
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Text("Actron protected local Inspector")
        Text(message)
        OwnerConnection(status, session)
        Text("Requests: $requests")
        val phase = snapshot.context
        Text("Search: ${phase.offlinePhase()}")
        when (phase) {
            is CitySearchState.Idle -> Button(onClick = { session.search() }) { Text("Start synthetic search") }
            is CitySearchState.Loading -> Button(onClick = session::complete) { Text("Complete synthetic search") }
            else -> Unit
        }
        Button(onClick = stop) { Text("Stop session") }
    }
}

@Composable
private fun OwnerConnection(
    status: ProtectedOwnerStatus,
    session: ProtectedAndroidOwnerSession,
) {
    when (status) {
        ProtectedOwnerStatus.Ready -> {
            Button(onClick = session::connect) { Text("Connect local viewer") }
        }

        ProtectedOwnerStatus.Connecting -> {
            Text("Connecting local viewer")
        }

        is ProtectedOwnerStatus.Pending -> {
            Text("Allow this viewer?")
            Button(onClick = { session.consent.decide(status.request, true) }) { Text("Allow viewer") }
            Button(onClick = { session.consent.decide(status.request, false) }) { Text("Cancel viewer") }
        }

        ProtectedOwnerStatus.Authorized -> {
            Text("Viewer approved")
        }

        ProtectedOwnerStatus.Closed -> {
            Text("Session closed")
        }
    }
}
