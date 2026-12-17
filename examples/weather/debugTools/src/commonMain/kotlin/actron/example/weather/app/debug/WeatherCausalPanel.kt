package actron.example.weather.app.debug

import actron.example.weather.debug.resources.Res
import actron.example.weather.debug.resources.causal_close
import actron.example.weather.debug.resources.causal_gap
import actron.example.weather.debug.resources.causal_no_event
import actron.example.weather.debug.resources.causal_return
import actron.example.weather.debug.resources.causal_sequence
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource

private sealed interface CausalPanelPage {
    data object Hidden : CausalPanelPage

    data class Sequence(
        val anchorId: Long,
    ) : CausalPanelPage

    data class Event(
        val anchorId: Long,
    ) : CausalPanelPage
}

@Composable
internal fun WeatherCausalAction(history: WeatherHistory) {
    var page: CausalPanelPage by remember { mutableStateOf(CausalPanelPage.Hidden) }
    val entries by history.timeline.entries.collectAsState()
    when (val current = page) {
        CausalPanelPage.Hidden -> {
            for (selection in history.panel.selection) {
                TextButton(
                    onClick = { page = CausalPanelPage.Sequence(selection.id) },
                    modifier = Modifier.testTag("weather-causal-open"),
                ) { Text(stringResource(Res.string.causal_sequence)) }
            }
        }

        is CausalPanelPage.Sequence -> {
            val sequence = remember(history, entries, current.anchorId) { history.causalSequence(current.anchorId) }
            WeatherCausalDialog(
                sequence,
                close = { page = CausalPanelPage.Hidden },
                open = { id ->
                    entries.firstOrNull { it.id == id }?.let {
                        history.panel.select(it)
                        page = CausalPanelPage.Event(current.anchorId)
                    }
                },
            )
        }

        is CausalPanelPage.Event -> {
            TextButton(
                onClick = {
                    entries.firstOrNull { it.id == current.anchorId }?.let(history.panel::select)
                    page = CausalPanelPage.Sequence(current.anchorId)
                },
                modifier = Modifier.testTag("weather-causal-return"),
            ) { Text(stringResource(Res.string.causal_return)) }
        }
    }
}

@Composable
private fun WeatherCausalDialog(
    sequence: WeatherCausalSequence,
    close: () -> Unit,
    open: (Long) -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(Res.string.causal_sequence)) },
        text = {
            when (sequence) {
                WeatherCausalSequence.Unavailable -> Text(stringResource(Res.string.causal_no_event))
                is WeatherCausalSequence.Available -> WeatherCausalDiagram(sequence, open)
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(Res.string.causal_close)) } },
    )
}

private val laneWidth = 128.dp

@Composable
private fun WeatherCausalDiagram(
    sequence: WeatherCausalSequence.Available,
    open: (Long) -> Unit,
) {
    Column(Modifier.horizontalScroll(rememberScrollState()).testTag("weather-causal-diagram")) {
        Row {
            sequence.participants.forEach { participant ->
                Text(participant, modifier = Modifier.width(laneWidth).padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
        LazyColumn(Modifier.width(laneWidth * sequence.participants.size).heightIn(max = 350.dp)) {
            items(sequence.rows, key = { it.sequence }) { row ->
                WeatherCausalDiagramRow(row, sequence.participants.size, open)
            }
        }
    }
}

@Composable
private fun WeatherCausalDiagramRow(
    row: WeatherCausalRow,
    lanes: Int,
    open: (Long) -> Unit,
) {
    val to =
        when (val route = row.route) {
            is WeatherCausalRoute.Local -> route.column
            is WeatherCausalRoute.Gap -> route.to
            is WeatherCausalRoute.Linked -> route.to
        }
    val color = MaterialTheme.colorScheme.primary
    val guide = MaterialTheme.colorScheme.outlineVariant
    Column {
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            fun x(column: Int) = (column + 0.5f) * laneWidth.toPx()
            val y = size.height / 2f

            fun point(column: Int) = Offset(x(column), y)
            repeat(lanes) { column -> drawLine(guide, Offset(x(column), 0f), Offset(x(column), size.height), 1.dp.toPx()) }
            when (val route = row.route) {
                is WeatherCausalRoute.Local -> {
                    drawCircle(color, 3.dp.toPx(), point(to))
                }

                is WeatherCausalRoute.Gap -> {
                    drawCircle(guide, 4.dp.toPx(), point(to))
                }

                is WeatherCausalRoute.Linked -> {
                    val tip = point(to)
                    if (route.from == to) {
                        val bend = 12.dp.toPx()
                        val top = Offset(tip.x, tip.y - 6.dp.toPx())
                        drawLine(color, top, top + Offset(bend, 0f))
                        drawLine(color, top + Offset(bend, 0f), tip + Offset(bend, 0f))
                        drawArrow(tip + Offset(bend, 0f), tip, color)
                    } else {
                        drawArrow(point(route.from), tip, color)
                    }
                }
            }
        }
        WeatherCausalRowLabel(row, open)
    }
}

@Composable
private fun WeatherCausalRowLabel(
    row: WeatherCausalRow,
    open: (Long) -> Unit,
) {
    if (row.route is WeatherCausalRoute.Gap) {
        Text(stringResource(Res.string.causal_gap), style = MaterialTheme.typography.labelSmall)
    }
    TextButton(onClick = { open(row.entryId) }, modifier = Modifier.testTag("weather-causal-event-${row.entryId}")) {
        Text(row.label)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawArrow(
    from: Offset,
    to: Offset,
    color: androidx.compose.ui.graphics.Color,
) {
    val head = if (from.x < to.x) -5.dp.toPx() else 5.dp.toPx()
    drawLine(color, from, to, 1.5.dp.toPx(), StrokeCap.Round)
    drawLine(color, to, to + Offset(head, -4.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
    drawLine(color, to, to + Offset(head, 4.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
}
