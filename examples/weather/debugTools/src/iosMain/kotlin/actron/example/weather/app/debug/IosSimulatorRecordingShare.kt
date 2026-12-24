package actron.example.weather.app.debug

import actron.example.weather.debug.resources.Res
import actron.example.weather.debug.resources.ios_simulator_share_action
import actron.example.weather.debug.resources.ios_simulator_share_pairing
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource

/** The Swift Debug Simulator host decides whether to supply this one-shot local writer. */
interface IosSimulatorRecordingShare {
    fun write(
        pairingCode: String,
        frozenRecording: ByteArray,
        written: () -> Unit,
        unavailable: () -> Unit,
    ): () -> Unit
}

@Composable
internal fun SimulatorRecordingShareAction(
    writer: IosSimulatorRecordingShare,
    initialPairingCode: String = "",
    start: (WeatherShareSender) -> Unit,
) {
    var pairingCode by remember(initialPairingCode) { mutableStateOf(initialPairingCode) }
    OutlinedTextField(
        value = pairingCode,
        onValueChange = { pairingCode = it.take(53) },
        modifier = Modifier.testTag("ios-simulator-share-pairing"),
        label = { Text(stringResource(Res.string.ios_simulator_share_pairing)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
    )
    TextButton(
        onClick = {
            val confirmedCode = pairingCode
            start(WeatherShareSender { bytes -> writer.writeConfirmed(confirmedCode, bytes) })
        },
        enabled = pairingCode.isNotBlank(),
        modifier = Modifier.testTag("ios-simulator-share-send"),
    ) { Text(stringResource(Res.string.ios_simulator_share_action)) }
}

internal suspend fun IosSimulatorRecordingShare.writeConfirmed(
    pairingCode: String,
    frozenRecording: ByteArray,
): WeatherShareDelivery {
    currentCoroutineContext().ensureActive()
    val result = CompletableDeferred<WeatherShareDelivery>()
    val cancel =
        write(
            pairingCode,
            frozenRecording,
            written = { result.complete(WeatherShareDelivery.Written) },
            unavailable = { result.complete(WeatherShareDelivery.Unavailable) },
        )
    return try {
        result.await()
    } catch (cancelled: CancellationException) {
        result.cancel(cancelled)
        cancel()
        throw cancelled
    }
}
