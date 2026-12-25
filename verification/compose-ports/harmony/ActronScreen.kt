package com.tencent.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private fun smokePassed(
    status: Int,
    phases: List<Int>,
): Boolean = status == 0 && phases == listOf(0, 1, 2)

@Composable
internal fun ActronComposeProbe() {
    val scope = rememberCoroutineScope()
    val runs = remember { mutableStateOf(0) }
    val canRun = remember { mutableStateOf(true) }
    val phases = remember { mutableStateOf(emptyList<Int>()) }
    val outcome = remember { mutableStateOf("Ready") }
    MaterialTheme {
        Column(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colors.background),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Runs: ${runs.value}")
            Text(
                phases.value.joinToString(" → ") {
                    when (it) {
                        0 -> "Idle"
                        1 -> "Loading"
                        2 -> "Done"
                        else -> "Unexpected($it)"
                    }
                },
            )
            Text(outcome.value)
            Text(
                text = "Run Actron",
                modifier =
                    Modifier
                        .clickable(enabled = canRun.value) {
                            if (canRun.value) {
                                canRun.value = false
                                phases.value = emptyList()
                                outcome.value = "Running"
                                scope.launch {
                                    try {
                                        val status = observeActronSmoke { phase -> phases.value = phases.value + phase }
                                        if (smokePassed(status, phases.value)) {
                                            runs.value++
                                            outcome.value = "Actron smoke passed"
                                        } else {
                                            outcome.value = "Actron smoke failed (status $status)"
                                        }
                                    } finally {
                                        canRun.value = true
                                    }
                                }
                            }
                        }.padding(16.dp),
            )
        }
    }
}
