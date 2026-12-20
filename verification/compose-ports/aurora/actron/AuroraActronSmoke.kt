@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package ru.auroraos.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.delay
import platform.posix.RTLD_LOCAL
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym

private const val ID = "io.github.romann1.ActronComposeSmoke"

private class AuroraActronBridge {
    // Keep the private handle for this application's lifetime; the worker is detached.
    private val handle = checkNotNull(dlopen("/usr/share/$ID/lib/libactron_aurora_bridge.so", RTLD_NOW or RTLD_LOCAL))
    private val start = checkNotNull(dlsym(handle, "actron_aurora_bridge_start")).reinterpret<CFunction<() -> Int>>()
    private val poll = checkNotNull(dlsym(handle, "actron_aurora_bridge_poll")).reinterpret<CFunction<() -> Int>>()

    fun startRun(): Int = start()

    fun pollOnce(): Int = poll()
}

private sealed interface BridgeState {
    data class Ready(
        val bridge: AuroraActronBridge,
    ) : BridgeState

    data object Unavailable : BridgeState
}

private enum class RunStatus(
    val label: String,
    val canRun: Boolean,
    val running: Boolean = false,
) {
    Unavailable("Actron could not load", canRun = false),
    Ready("Ready", canRun = true),
    Running("Running Actron", canRun = false, running = true),
    Success("Actron verified", canRun = true),
    StartFailure("Actron could not start", canRun = true),
    RunFailure("Actron failed", canRun = true),
}

private data class SmokeScreen(
    val status: RunStatus,
    val runs: Int = 0,
    val phases: List<String> = emptyList(),
) {
    val hasPhases: Boolean get() = phases.isNotEmpty()
}

private class SmokeModel(
    private val access: BridgeState,
) {
    var screen =
        SmokeScreen(
            status =
                when (access) {
                    is BridgeState.Ready -> RunStatus.Ready
                    BridgeState.Unavailable -> RunStatus.Unavailable
                },
        )
        private set

    fun start() {
        if (access !is BridgeState.Ready || !screen.status.canRun) return
        val status = if (access.bridge.startRun() == 0) RunStatus.Running else RunStatus.StartFailure
        screen = screen.copy(status = status, phases = emptyList())
    }

    fun poll() {
        if (access !is BridgeState.Ready || !screen.status.running) return
        screen =
            when (access.bridge.pollOnce()) {
                -1 -> screen
                0 -> screen.copy(phases = screen.phases + "Idle")
                1 -> screen.copy(phases = screen.phases + "Loading")
                2 -> screen.copy(phases = screen.phases + "Done")
                3 -> screen.copy(runs = screen.runs + 1, status = RunStatus.Success)
                else -> screen.copy(status = RunStatus.RunFailure)
            }
    }
}

fun main() =
    application(cover = {}) {
        val model =
            remember {
                val access =
                    runCatching(::AuroraActronBridge).fold(
                        onSuccess = { BridgeState.Ready(it) },
                        onFailure = { BridgeState.Unavailable },
                    )
                SmokeModel(access)
            }
        var screen by remember { mutableStateOf(model.screen) }

        LaunchedEffect(screen.status) {
            // Only the Compose owner renders phases. The native worker never touches UI state.
            while (screen.status.running) {
                model.poll()
                screen = model.screen
                if (screen.status.running) delay(32)
            }
        }

        MaterialTheme {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Runs: ${screen.runs}")
                Text(screen.status.label)
                if (screen.hasPhases) Text(screen.phases.joinToString(" → "))
                Button(
                    enabled = screen.status.canRun,
                    onClick = {
                        model.start()
                        screen = model.screen
                    },
                ) { Text("Run") }
            }
        }
    }
