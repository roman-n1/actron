package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager

/** Reverse navigation highlights only a unique, current transition identified by the export. */
internal class CitySearchCaretHighlight(
    private val project: Project,
    private val source: VirtualFile,
    private val editor: Editor,
    private val diagram: DiagramPanel,
) {
    private val listeners = checkNotNull(Disposer.newDisposable())
    private var modelListeners = checkNotNull(Disposer.newDisposable())
    private var binding: Binding = Binding.Empty

    init {
        editor.caretModel.addCaretListener(
            object : CaretListener {
                override fun caretPositionChanged(event: CaretEvent) = update()

                override fun caretAdded(event: CaretEvent) = update()

                override fun caretRemoved(event: CaretEvent) = update()
            },
            listeners,
        )
        editor.document.addDocumentListener(clearOnEdit(), listeners)
    }

    /** Called under the explicit Refresh read action, never on a caret move. */
    fun bind(
        file: JsonFile,
        model: RenderedModel.Open,
        edges: List<DiagramEdge>,
    ) {
        if (edges.size > 200) return
        val document = PsiDocumentManager.getInstance(project).getDocument(file) ?: return
        val locations = linkedMapOf<Int, MutableList<String>>()
        for (edge in edges) {
            ActronModel.source(project, file, edge.id) { descriptor ->
                if (descriptor.file == source) locations.getOrPut(descriptor.line) { mutableListOf() }.add(edge.id)
            }
        }
        binding = Binding.Fresh(model, editor.document.modificationStamp, locations)
        document.addDocumentListener(clearOnEdit(), modelListeners)
        update()
    }

    fun clear() {
        binding = Binding.Empty
        diagram.highlightTransition("")
        Disposer.dispose(modelListeners)
        modelListeners = checkNotNull(Disposer.newDisposable())
    }

    fun dispose() {
        Disposer.dispose(modelListeners)
        Disposer.dispose(listeners)
    }

    private fun clearOnEdit(): DocumentListener =
        object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                diagram.highlightTransition("")
            }
        }

    private fun update() {
        ReadAction.run<RuntimeException> {
            var id = ""
            val fresh = binding
            if (fresh is Binding.Fresh && editor.caretModel.caretCount == 1 && editor.document.modificationStamp == fresh.sourceStamp) {
                fresh.model.withCurrent {
                    val line = checkNotNull(editor.caretModel.logicalPosition).line
                    id =
                        fresh.locations[line]
                            .orEmpty()
                            .singleOrNull()
                            .orEmpty()
                }
            }
            diagram.highlightTransition(id)
        }
    }

    private sealed interface Binding {
        data object Empty : Binding

        data class Fresh(
            val model: RenderedModel.Open,
            val sourceStamp: Long,
            val locations: Map<Int, List<String>>,
        ) : Binding
    }
}
