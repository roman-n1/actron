package actron.ide

import java.awt.BasicStroke
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.Shape
import java.awt.geom.Path2D
import java.awt.geom.QuadCurve2D
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class DiagramRoute(
    val id: String,
    private val shaft: QuadCurve2D.Double,
) {
    private val hitArea: Shape = checkNotNull(BasicStroke(10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(shaft))

    fun contains(point: Point): Boolean = hitArea.contains(point)

    fun midpoint(): Point =
        Point(
            ((shaft.x1 + 2 * shaft.ctrlX + shaft.x2) / 4).roundToInt(),
            ((shaft.y1 + 2 * shaft.ctrlY + shaft.y2) / 4).roundToInt(),
        )

    fun draw(graphics: Graphics2D) {
        graphics.draw(shaft)
        val dx = shaft.x2 - shaft.ctrlX
        val dy = shaft.y2 - shaft.ctrlY
        val length = hypot(dx, dy)
        if (length == 0.0) return
        val arrowX = shaft.x2 - 8 * dx / length
        val arrowY = shaft.y2 - 8 * dy / length
        val normalX = -4 * dy / length
        val normalY = 4 * dx / length
        graphics.fill(
            Path2D.Double().apply {
                moveTo(shaft.x2, shaft.y2)
                lineTo(arrowX + normalX, arrowY + normalY)
                lineTo(arrowX - normalX, arrowY - normalY)
                closePath()
            },
        )
    }
}

internal fun diagramRoutes(
    nodes: List<String>,
    edges: List<DiagramEdge>,
    bounds: (Int) -> Rectangle,
): List<DiagramRoute> {
    val positions = nodes.withIndex().associate { it.value to it.index }
    return edges.groupBy { it.source to it.target }.flatMap { (endpoints, group) ->
        val from = positions[endpoints.first] ?: return@flatMap emptyList()
        val to = positions[endpoints.second] ?: return@flatMap emptyList()
        val start = bounds(from)
        val end = bounds(to)
        group.sortedBy { it.id }.mapIndexed { index, edge ->
            val spread = index - (group.size - 1) / 2.0
            DiagramRoute(edge.id, routeBetween(start, end, spread))
        }
    }
}

private fun routeBetween(
    start: Rectangle,
    end: Rectangle,
    spread: Double,
): QuadCurve2D.Double {
    if (start == end) {
        // Loop routes share their attachment points; the text list is the fallback near those points.
        val reach = start.maxX + 52 + spread * 25
        return QuadCurve2D.Double(start.maxX, start.centerY + 12, reach, start.centerY, start.maxX, start.centerY - 12)
    }
    val startX = start.centerX
    val startY = start.maxY
    val endX = end.centerX
    val endY = end.minY
    val dx = endX - startX
    val dy = endY - startY
    val shift = 32 * spread / hypot(dx, dy)
    val midX = (startX + endX) / 2 - dy * shift
    val midY = (startY + endY) / 2 + dx * shift
    return QuadCurve2D.Double(startX, startY, midX, midY, endX, endY)
}
