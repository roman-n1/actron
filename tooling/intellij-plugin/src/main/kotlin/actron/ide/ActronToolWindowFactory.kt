package actron.ide

import com.intellij.find.FindManager
import com.intellij.json.psi.*
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.psi.PsiManager
import com.intellij.ui.content.ContentFactory
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*

class ActronToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(
        project: Project,
        toolWindow: ToolWindow,
    ) {
        val container = JPanel(BorderLayout())
        val status = JLabel("Open a model.actron.json export, then Refresh.")
        val diagram = DiagramPanel()
        val rows = DefaultListModel<String>()
        val list: JList<String> = JList(rows)
        var selection: RenderedModel = RenderedModel.Awaiting
        var keys = emptyList<String>()

        fun withCurrentModel(accept: (JsonFile) -> Unit) {
            val opened = selection as? RenderedModel.Open ?: return
            if (!opened.withCurrent(accept)) status.text = "The exported model changed. Refresh before navigating or finding usages."
        }

        fun navigate(key: String) {
            ReadAction.run<RuntimeException> {
                withCurrentModel { opened ->
                    val outcome = ActronModel.source(project, opened, key) { it.navigate(true) }
                    status.text =
                        when (outcome) {
                            SourceNavigation.Opened -> "Opened the verified source location."
                            SourceNavigation.Unmapped -> "No source location recorded; showing the model declaration."
                            SourceNavigation.Unverified -> "Source location is unverified; showing the model declaration."
                            SourceNavigation.Stale -> "Source location is stale or invalid; showing the model declaration."
                        }
                    if (outcome != SourceNavigation.Opened) {
                        val declaration = ActronModel.declarations(opened, key).singleOrNull() ?: return@withCurrentModel
                        OpenFileDescriptor(project, declaration.containingFile.virtualFile, declaration.textOffset).navigate(true)
                    }
                }
            }
        }

        fun load(file: JsonFile) {
            ActronModel.withModel(file) { model ->
                selection = RenderedModel.capture(file)
                if (selection == RenderedModel.Awaiting) {
                    status.text = "Refresh again after the model changes are committed by the IDE."
                    return@withModel
                }
                val graph = readDiagram(file, model)
                diagram.load(graph.nodes, graph.edges, graph.active, ::navigate)
                rows.clear()
                graph.edges.forEach { rows.addElement("${it.id}: ${it.source} —${it.label}→ ${it.target}") }
                keys = graph.edges.map { it.id }
                status.text = "${graph.nodes.size} states, ${graph.edges.size} transitions; double-click a node or an unambiguous edge to navigate."
            }
        }

        val refresh =
            JButton("Refresh").apply {
                addActionListener { _: java.awt.event.ActionEvent ->
                    ReadAction.run<RuntimeException> {
                        selection = RenderedModel.Awaiting
                        status.text = "Select a format-1 .actron.json export or the Weather CitySearchMachine.kt example."
                        diagram.load(emptyList(), emptyList(), emptySet(), ::navigate)
                        rows.clear()
                        keys = emptyList()
                        val selected =
                            FileEditorManager
                                .getInstance(project)
                                .selectedFiles
                                .filterNotNull()
                        val activeFile = selected.firstOrNull() ?: return@run
                        if (activeFile.name == "CitySearchMachine.kt") {
                            status.text = "No matching City Search export. Run exportCitySearchPreview, then Refresh."
                            withCitySearchPreview(project, activeFile, ::load)
                            return@run
                        }
                        val virtual = selected.firstOrNull { it.name.endsWith(".actron.json") } ?: return@run
                        val file = PsiManager.getInstance(project).findFile(virtual) as? JsonFile ?: return@run
                        load(file)
                    }
                }
            }
        val usages =
            JButton("Find usages").apply {
                addActionListener { _: java.awt.event.ActionEvent ->
                    val key = keys.getOrNull(list.selectedIndex) ?: return@addActionListener
                    val declarations = mutableListOf<JsonStringLiteral>()
                    ReadAction.run<RuntimeException> {
                        withCurrentModel { declarations.addAll(ActronModel.declarations(it, key)) }
                    }
                    val declaration = declarations.singleOrNull() ?: return@addActionListener
                    FindManager.getInstance(project).findUsages(declaration)
                }
            }
        list.addMouseListener(
            object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount == 2) keys.getOrNull(list.selectedIndex)?.let(::navigate)
                }
            },
        )
        val controls =
            JPanel(FlowLayout(FlowLayout.LEFT)).apply {
                add(refresh)
                add(usages)
                add(status)
            }
        container.add(controls, BorderLayout.NORTH)
        container.add(JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(diagram), JScrollPane(list)).apply { resizeWeight = 0.8 }, BorderLayout.CENTER)
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(container, "Behaviour", false))
    }
}

internal data class DiagramEdge(
    val id: String,
    val source: String,
    val target: String,
    val label: String,
)

/** Native drawing only: model labels are text, no HTML/JavaScript or external renderer is executed. */
internal class DiagramPanel : JPanel() {
    private var nodes = emptyList<String>()
    private var routes = emptyList<DiagramRoute>()
    private var active = emptySet<String>()
    private var onNavigate: (String) -> Unit = {}

    @Volatile
    internal var highlightedTransition = ""
        private set

    @Volatile
    internal var observedTransitions = emptySet<String>()
        private set

    fun showObservedTransitions(ids: Set<String>) {
        if (observedTransitions == ids) return
        observedTransitions = ids
        repaint()
    }

    fun highlightTransition(id: String) {
        if (highlightedTransition == id) return
        highlightedTransition = id
        repaint()
    }

    private fun bounds(index: Int) = Rectangle(30 + (index % 4) * 220, 40 + (index / 4) * 140, 160, 50)

    init {
        background = Color.WHITE
        addMouseListener(
            object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount != 2) return
                    val node = nodes.indices.firstOrNull { bounds(it).contains(e.point) } ?: -1
                    if (node >= 0) {
                        onNavigate("state:${nodes[node]}")
                        return
                    }
                    routes.singleOrNull { it.contains(e.point) }?.let { onNavigate(it.id) }
                }
            },
        )
    }

    fun load(
        nodes: List<String>,
        edges: List<DiagramEdge>,
        active: Set<String>,
        navigate: (String) -> Unit,
    ) {
        highlightedTransition = ""
        observedTransitions = emptySet()
        this.nodes = nodes.take(200)
        this.routes = diagramRoutes(this.nodes, edges, ::bounds)
        this.active = active
        this.onNavigate = navigate
        preferredSize = Dimension(920, maxOf(200, ((this.nodes.size + 3) / 4) * 140 + 80))
        revalidate()
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val graphics = g as Graphics2D
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.color = Color.GRAY
        routes.forEach { it.draw(graphics) }
        routes.singleOrNull { it.id == highlightedTransition }?.let { route ->
            val original = checkNotNull(graphics.stroke)
            graphics.stroke = BasicStroke(3f)
            graphics.color = Color(37, 99, 235)
            route.draw(graphics)
            graphics.stroke = original
        }
        val observed = observedTransitions
        if (observed.isNotEmpty()) {
            graphics.color = Color(16, 105, 78)
            graphics.drawOval(20, 12, 8, 8)
            graphics.drawString("Observed in this offline run", 34, 20)
            routes.filter { it.id in observed }.forEach { route ->
                val center = route.midpoint()
                graphics.drawOval(center.x - 4, center.y - 4, 8, 8)
            }
        }
        nodes.forEachIndexed { index, label ->
            val box = bounds(index)
            graphics.color = if (label in active) Color(201, 236, 212) else Color(235, 242, 250)
            graphics.fillRoundRect(box.x, box.y, box.width, box.height, 12, 12)
            graphics.color = Color.DARK_GRAY
            graphics.drawRoundRect(box.x, box.y, box.width, box.height, 12, 12)
            graphics.drawString(label.take(22), box.x + 8, box.y + 29)
        }
        if (nodes.size == 200) graphics.drawString("Canvas shows the first 200 nodes; the transition list remains complete.", 20, 34)
    }
}
