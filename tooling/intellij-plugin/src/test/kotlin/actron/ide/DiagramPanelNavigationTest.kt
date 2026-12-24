package actron.ide

import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities

class DiagramPanelNavigationTest {
    @Test
    fun parallelArrowsNavigateByExactEdgeAndAmbiguousJunctionDoesNotNavigate() {
        SwingUtilities.invokeAndWait {
            val from = "Search.Waiting"
            val to = "Search.Loading"
            val nodes = listOf(from, to)
            val edges =
                listOf(
                    DiagramEdge("transition:4", from, to, "ChangeQuery"),
                    DiagramEdge("transition:8", from, to, "Retry"),
                )
            val visited = mutableListOf<String>()
            val panel = DiagramPanel().apply { load(nodes, edges, emptySet()) { visited += it } }
            val first = Rectangle(30, 40, 160, 50)
            val second = Rectangle(250, 40, 160, 50)
            val routes = diagramRoutes(nodes, edges) { listOf(first, second)[it] }
            routes.forEach { doubleClick(panel, it.midpoint()) }
            doubleClick(panel, Point(first.centerX.toInt(), first.maxY.toInt()))
            doubleClick(panel, Point(first.centerX.toInt(), first.centerY.toInt()))
            assertEquals(listOf("transition:4", "transition:8", "state:$from"), visited)
        }
    }

    private fun doubleClick(
        panel: DiagramPanel,
        point: Point,
    ) {
        panel.dispatchEvent(MouseEvent(panel, MouseEvent.MOUSE_CLICKED, 0, 0, point.x, point.y, 2, false, MouseEvent.BUTTON1))
    }
}
