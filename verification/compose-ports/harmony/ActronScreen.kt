package com.tencent.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.Checkbox
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.lightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.InteropContainer
import androidx.compose.ui.napi.js
import androidx.compose.ui.unit.dp
import com.tencent.compose.sample.ArkUIView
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
    val showDetail = remember { mutableStateOf(false) }
    MaterialTheme(colors = lightColors(primary = Color(0xFF355D97))) {
        Column(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colors.background),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(0.85f),
                shape = RoundedCornerShape(20.dp),
                elevation = 6.dp,
                backgroundColor = Color(0xFFE2ECFF),
            ) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Runs: ${runs.value}", color = Color(0xFF12345A))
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
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Color(0xFFFFFFFF))
                            .border(1.dp, Color(0xFF355D97), RoundedCornerShape(11.dp)),
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(
                                color = Color(0xFF27A16D),
                                size = Size(size.width * (runs.value.coerceAtMost(2) / 2f), size.height),
                            )
                        }
                    }
                    Button(
                        enabled = canRun.value,
                        onClick = {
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
                        },
                    ) { Text("Run Actron") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = showDetail.value, onCheckedChange = { showDetail.value = it })
                        Text("Show details")
                    }
                    if (showDetail.value) {
                        Text("Observed phases: ${phases.value.size}")
                    }
                }
            }
            Row(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NativeLayer("BACK", InteropContainer.BACK, "#FFFFA600")
                NativeLayer("FORE", InteropContainer.FORE, "#FF94D8A5")
                NativeLayer("TOUCH", InteropContainer.TOUCHABLE, "#FFA8C5FF")
            }
        }
    }
}

@Composable
private fun NativeLayer(
    label: String,
    container: InteropContainer,
    color: String,
) {
    ArkUIView(
        name = "text",
        modifier = Modifier.width(92.dp).height(48.dp),
        parameter =
            remember(label, color) {
                js {
                    "id"(label)
                    "text"("ArkUI")
                    "backgroundColor"(color)
                }
            },
        container = container,
    )
}
