package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VFileProperty

/** An observation belongs to a fresh local export, not to an arbitrary report with matching IDs. */
internal class CitySearchObservationOverlay(
    private val source: Document,
    private val diagram: DiagramPanel,
) {
    private var listeners = checkNotNull(Disposer.newDisposable())

    fun bind(
        file: JsonFile,
        observed: Set<String>,
    ) {
        clear()
        if (observed.isEmpty()) return
        val virtual = file.virtualFile ?: return
        val stampFile = virtual.parent?.findChild("${virtual.name}.sources.txt") ?: return
        if (stampFile.`is`(VFileProperty.SYMLINK)) return
        val documents = FileDocumentManager.getInstance()
        val model = documents.getDocument(virtual) ?: return
        val stamp = documents.getDocument(stampFile) ?: return
        if (!SourceFreshness.read(stamp, model).contains(CITY_SEARCH_SOURCE, source, 1)) return

        val invalidate =
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    diagram.showObservedTransitions(emptySet())
                }
            }
        listOf(source, model, stamp).forEach { it.addDocumentListener(invalidate, listeners) }
        diagram.showObservedTransitions(observed)
    }

    fun clear() {
        dispose()
        listeners = checkNotNull(Disposer.newDisposable())
        diagram.showObservedTransitions(emptySet())
    }

    fun dispose() = Disposer.dispose(listeners)
}
