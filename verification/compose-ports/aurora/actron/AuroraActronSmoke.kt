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

fun main() =
    application(cover = {}) {
        val state =
            remember {
                runCatching(::AuroraActronBridge).fold(
                    onSuccess = { BridgeState.Ready(it) },
                    onFailure = { BridgeState.Unavailable },
                )
            }
        var runs by remember { mutableStateOf(0) }
        var request by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(if (state is BridgeState.Ready) "Ready" else "Actron could not load") }
        var phases by remember { mutableStateOf(emptyList<String>()) }

        LaunchedEffect(request) {
            if (!request || state !is BridgeState.Ready) return@LaunchedEffect
            if (state.bridge.startRun() != 0) {
                status = "Actron could not start"
                request = false
                return@LaunchedEffect
            }

            // Only the Compose owner renders phases. The native worker never touches UI state.
            while (request) {
                when (state.bridge.pollOnce()) {
                    -1 -> {
                        Unit
                    }

                    0 -> {
                        phases = phases + "Idle"
                    }

                    1 -> {
                        phases = phases + "Loading"
                    }

                    2 -> {
                        phases = phases + "Done"
                    }

                    3 -> {
                        runs += 1
                        status = "Actron verified"
                        request = false
                    }

                    else -> {
                        status = "Actron failed"
                        request = false
                    }
                }
                if (request) delay(32)
            }
        }

        MaterialTheme {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Runs: $runs")
                Text(status)
                if (phases.isNotEmpty()) Text(phases.joinToString(" → "))
                Button(
                    enabled = state is BridgeState.Ready && !request,
                    onClick = {
                        phases = emptyList()
                        status = "Running Actron"
                        request = true
                    },
                ) { Text("Run") }
            }
        }
    }
