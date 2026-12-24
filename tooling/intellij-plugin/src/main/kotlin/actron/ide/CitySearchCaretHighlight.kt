package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonProperty
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VFileProperty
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
        val virtual = file.virtualFile ?: return
        val stampFile = virtual.parent?.findChild("${virtual.name}.sources.txt") ?: return
        if (stampFile.`is`(VFileProperty.SYMLINK)) return
        val stamp = FileDocumentManager.getInstance().getDocument(stampFile) ?: return
        val locations = linkedMapOf<Int, String>()
        val graphIds = edges.mapTo(mutableSetOf()) { it.id }
        for ((line, declarations) in declaredLines(file)) {
            val id = declarations.singleOrNull()?.takeIf { it in graphIds } ?: continue
            ActronModel.source(project, file, id) { descriptor ->
                if (descriptor.file == source) locations[line] = id
            }
        }
        binding = Binding.Fresh(model, editor.document.modificationStamp, stamp, stamp.modificationStamp, locations)
        document.addDocumentListener(clearOnEdit(), modelListeners)
        stamp.addDocumentListener(clearOnEdit(), modelListeners)
        update()
    }

    /** Count conflicting declarations before resolving or normalizing their editor descriptors. */
    private fun declaredLines(file: JsonFile): Map<Int, List<String>> {
        val locations = linkedMapOf<Int, MutableList<String>>()
        ActronModel.withRoot(file) { root ->
            val declared = root.findProperty("sources")?.value as? JsonObject ?: return@withRoot
            val properties = declared.propertyList.filterIsInstance<JsonProperty>()
            if (properties.size > 200) return@withRoot
            for (property in properties) {
                val id = checkNotNull(property.name)
                if (!id.startsWith("transition:")) continue
                val entry = property.value as? JsonObject ?: continue
                var sameSource = false
                ActronModel.text(entry, "path") { sameSource = it == CITY_SEARCH_SOURCE }
                if (!sameSource) continue
                val line =
                    entry
                        .findProperty("line")
                        ?.value
                        ?.text
                        ?.toIntOrNull() ?: continue
                if (line > 0) locations.getOrPut(line - 1) { mutableListOf() }.add(id)
            }
        }
        return locations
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
                binding = Binding.Empty
                diagram.highlightTransition("")
            }
        }

    private fun update() {
        ReadAction.run<RuntimeException> {
            var id = ""
            val fresh = binding
            if (
                fresh is Binding.Fresh &&
                editor.caretModel.caretCount == 1 &&
                editor.document.modificationStamp == fresh.sourceStamp &&
                fresh.stamp.modificationStamp == fresh.stampRevision
            ) {
                fresh.model.withCurrent {
                    val line = checkNotNull(editor.caretModel.logicalPosition).line
                    id = fresh.locations[line].orEmpty()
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
            val stamp: Document,
            val stampRevision: Long,
            val locations: Map<Int, String>,
        ) : Binding
    }
}
