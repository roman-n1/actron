package actron.ide

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import java.io.File
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane

// Exact local paths, the text editor, and one explicitly exported JSON file do not need indexes.
// Keep one provider through indexing rather than asking the platform to insert it on completion.
class CitySearchSplitEditorProvider :
    FileEditorProvider,
    DumbAware {
    override fun accept(
        project: Project,
        file: VirtualFile,
    ): Boolean {
        if (!file.isInLocalFileSystem || file.name != "CitySearchMachine.kt") return false
        val base = project.basePath ?: return false
        return File(base, CITY_SEARCH_SOURCE).toPath().normalize() == File(file.path).toPath().normalize()
    }

    override fun createEditor(
        project: Project,
        file: VirtualFile,
    ): FileEditor {
        val text = checkNotNull(TextEditorProvider.getInstance()).createEditor(project, file) as TextEditor
        val graph = CitySearchGraphEditor(project, file, text.editor)
        return TextEditorWithPreview(text, graph, "Actron Split", TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW)
    }

    override fun getEditorTypeId(): String = "actron.weather.city-search"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR
}

private class CitySearchGraphEditor(
    private val project: Project,
    private val source: VirtualFile,
    private val editor: Editor,
) : UserDataHolderBase(),
    FileEditor {
    private val diagram = DiagramPanel()
    private val caretHighlight = CitySearchCaretHighlight(project, source, editor, diagram)
    private val observationOverlay = CitySearchObservationOverlay(editor.document, diagram)
    private val status = JLabel("Run exportCitySearchPreview, then Refresh.")
    private var model: RenderedModel = RenderedModel.Awaiting
    private val panel =
        JPanel(BorderLayout()).apply {
            add(
                JPanel(BorderLayout()).apply {
                    val refreshButton =
                        JButton("Refresh").apply {
                            addActionListener { _: java.awt.event.ActionEvent -> refresh() }
                        }
                    add(refreshButton, BorderLayout.WEST)
                    add(status, BorderLayout.CENTER)
                },
                BorderLayout.NORTH,
            )
            add(JScrollPane(diagram), BorderLayout.CENTER)
        }

    private fun refresh() {
        ReadAction.run<RuntimeException> {
            model = RenderedModel.Awaiting
            caretHighlight.clear()
            observationOverlay.clear()
            status.text = "Run exportCitySearchPreview, then Refresh."
            diagram.load(emptyList(), emptyList(), emptySet(), ::navigate)
            withCitySearchPreview(project, source) { file ->
                ActronModel.withModel(file) { json ->
                    val current = RenderedModel.capture(file)
                    model = current
                    if (current !is RenderedModel.Open) {
                        status.text = "Refresh again after the model changes are committed by the IDE."
                        return@withModel
                    }
                    val graph = readDiagram(file, json)
                    status.text = "Double-click an unambiguous transition to locate its Kotlin declaration."
                    diagram.load(graph.nodes, graph.edges, graph.active, ::navigate)
                    caretHighlight.bind(file, current, graph.edges)
                    observationOverlay.bind(file, graph.observedTransitions)
                }
            }
        }
    }

    private fun navigate(key: String) {
        ReadAction.run<RuntimeException> {
            val current = model as? RenderedModel.Open ?: return@run
            val currentModel =
                current.withCurrent { file ->
                    var movedCaret = false
                    val result =
                        ActronModel.source(project, file, key) { descriptor ->
                            if (descriptor.file == source) {
                                descriptor.navigateIn(editor)
                                movedCaret = true
                            }
                        }
                    status.text =
                        when (result) {
                            SourceNavigation.Opened -> if (movedCaret) "Opened the verified source location." else "This declaration is outside the current editor."
                            SourceNavigation.Unmapped -> "This transition has no Kotlin location in the export."
                            SourceNavigation.Unverified -> "Run exportCitySearchPreview to verify source locations."
                            SourceNavigation.Stale -> "The Kotlin text no longer matches the export."
                        }
                }
            if (!currentModel) status.text = "The exported model changed. Refresh before navigating."
        }
    }

    override fun getComponent(): JComponent = panel

    override fun getPreferredFocusedComponent(): JComponent = diagram

    override fun getName(): String = "City Search graph"

    override fun getFile(): VirtualFile = source

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = source.isValid

    override fun setState(state: FileEditorState) = Unit

    override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun dispose() {
        caretHighlight.dispose()
        observationOverlay.dispose()
    }
}
