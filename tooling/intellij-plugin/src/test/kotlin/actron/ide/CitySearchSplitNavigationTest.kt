package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.FileEditorManagerTestCase
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.security.MessageDigest
import java.util.HexFormat
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel

class CitySearchSplitNavigationTest : FileEditorManagerTestCase() {
    fun testNativeSplitMovesTheSameKotlinCaretForBothParallelEdgesAndRejectsAnUnsavedEdit() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        writeModel(content)
        val editorManager = checkNotNull(manager)
        editorManager.openFile(source, true)
        val editorsWithProviders = editorManager.getEditorsWithProviders(source)
        val editors = checkNotNull(editorsWithProviders.first)
        val providers = checkNotNull(editorsWithProviders.second)
        val ids = providers.map { checkNotNull(checkNotNull(it).editorTypeId) }
        val ordinary = ids.indexOfFirst { it == "text-editor" || it == "android-source-code" }
        val splitIndex = ids.indexOf("actron.weather.city-search")
        assertTrue("The normal text provider must precede Actron: $ids", ordinary in 0 until splitIndex)
        editorManager.setSelectedEditor(source, ids[ordinary])
        assertSame(editors[ordinary], editorManager.getSelectedEditor(source))
        val split = editors[splitIndex] as TextEditorWithPreview
        assertEquals("City Search graph", split.previewEditor.name)
        editorManager.setSelectedEditor(source, "actron.weather.city-search")
        assertSame(split, editorManager.getSelectedEditor(source))
        assertNotNull(split.component)
        split.setLayout(TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW)
        assertEquals(TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW, split.getLayout())

        val preview = split.previewEditor
        val header = (preview.component as JPanel).components.filterIsInstance<JPanel>().single()
        header.components
            .filterIsInstance<JButton>()
            .single { it.text == "Refresh" }
            .doClick(0)
        val diagram = preview.preferredFocusedComponent as DiagramPanel
        val editor = split.editor
        val routes = parallelMidpoints()
        val status = header.components.filterIsInstance<JLabel>().single()
        click(diagram, routes.getValue("transition:9"))
        assertEquals(status.text, 2, editor.caretModel.logicalPosition.line)
        click(diagram, routes.getValue("transition:10"))
        assertEquals(status.text, 5, editor.caretModel.logicalPosition.line)

        withUnsavedChange(editor.document, "// unsaved\n") {
            editor.caretModel.moveToLogicalPosition(LogicalPosition(0, 0))
            click(diagram, routes.getValue("transition:10"))
            assertEquals("The Kotlin text no longer matches the export.", status.text)
            assertEquals(0, editor.caretModel.logicalPosition.line)
        }
    }

    fun testCaretHighlightsOnlyAnExactFreshTransition() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        writeModel(content)
        val (split, diagram) = refreshSplit(source)
        val editor = split.editor

        editor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
        assertEquals("transition:9", diagram.highlightedTransition)
        editor.caretModel.moveToLogicalPosition(LogicalPosition(5, 0))
        assertEquals("transition:10", diagram.highlightedTransition)
        editor.caretModel.moveToLogicalPosition(LogicalPosition(4, 0))
        assertEquals("", diagram.highlightedTransition)

        editor.caretModel.moveToLogicalPosition(LogicalPosition(5, 0))
        withUnsavedChange(editor.document, "// unsaved\n") {
            assertEquals("", diagram.highlightedTransition)
            editor.caretModel.moveToLogicalPosition(LogicalPosition(3, 0))
            assertEquals("", diagram.highlightedTransition)
        }
    }

    fun testCaretDoesNotGuessBetweenTransitionsOnTheSameLine() {
        val content = "// Weather preview fixture\n\nfun first() = Unit; fun second() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        val file = writeModel(content, retryLine = 3)
        val psi = PsiManager.getInstance(project).findFile(file) as JsonFile
        assertTrue(
            ActronModel.withRoot(psi) { root ->
                val declarations = root.findProperty("sources")?.value as JsonObject
                for (id in listOf("transition:9", "transition:10")) {
                    val entry = declarations.findProperty(id)?.value as JsonObject
                    assertEquals("$id in the IDE's parsed export", "3", entry.findProperty("line")?.value?.text)
                }
            },
        )
        val (split, diagram) = refreshSplit(source)
        split.editor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
        assertEquals("", diagram.highlightedTransition)
    }

    fun testObservedRetryIsIndependentOfCaretAndClearsOnUnsavedEdit() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        writeModel(content, observed = "[10]")
        val (split, diagram) = refreshSplit(source)
        val editor = split.editor

        assertEquals(setOf("transition:10"), diagram.observedTransitions)
        editor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
        assertEquals("transition:9", diagram.highlightedTransition)
        assertEquals(setOf("transition:10"), diagram.observedTransitions)

        withUnsavedChange(editor.document, "// unsaved\n") {
            assertEquals(emptySet<String>(), diagram.observedTransitions)
            assertEquals("", diagram.highlightedTransition)
        }
    }

    fun testChangingTheExportInvalidatesObservedArrowsBeforeRefresh() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        val export = writeModel(content, observed = "[10]")
        val (_, diagram) = refreshSplit(source)
        assertEquals(setOf("transition:10"), diagram.observedTransitions)

        val modelDocument = checkNotNull(FileDocumentManager.getInstance().getDocument(export))
        withUnsavedChange(modelDocument, " ") {
            assertEquals(emptySet<String>(), diagram.observedTransitions)
        }
    }

    fun testEditingOnlyTheStampClearsTheCaretUntilExplicitRefresh() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        val export = writeModel(content, observed = "[10]")
        val (split, diagram) = refreshSplit(source)
        val editor = split.editor
        editor.caretModel.moveToLogicalPosition(LogicalPosition(5, 0))
        assertEquals("transition:10", diagram.highlightedTransition)
        assertEquals(setOf("transition:10"), diagram.observedTransitions)

        val stamp = checkNotNull(export.parent.findChild("${export.name}.sources.txt"))
        val document = checkNotNull(FileDocumentManager.getInstance().getDocument(stamp))
        withUnsavedChange(document, "// changed stamp\n") {
            assertEquals("", diagram.highlightedTransition)
            assertEquals(emptySet<String>(), diagram.observedTransitions)
            editor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
            editor.caretModel.moveToLogicalPosition(LogicalPosition(5, 0))
            assertEquals("", diagram.highlightedTransition)
        }
        assertEquals("", diagram.highlightedTransition)
    }

    private fun refreshSplit(source: VirtualFile): Pair<TextEditorWithPreview, DiagramPanel> {
        val editorManager = checkNotNull(manager)
        editorManager.openFile(source, true)
        val split = uniqueSplit(editorManager, source)
        editorManager.setSelectedEditor(source, "actron.weather.city-search")
        val preview = split.previewEditor
        val header = (preview.component as JPanel).components.filterIsInstance<JPanel>().single()
        header.components
            .filterIsInstance<JButton>()
            .single { it.text == "Refresh" }
            .doClick(0)
        assertEquals(
            "Double-click an unambiguous transition to locate its Kotlin declaration.",
            header.components
                .filterIsInstance<JLabel>()
                .single()
                .text,
        )
        return split to (preview.preferredFocusedComponent as DiagramPanel)
    }

    fun testOneNamedSplitRemainsAvailableWhileIndexesAreBeingBuilt() {
        val content = "// Weather preview fixture\n\nfun changeQuery() = Unit\n\n\nfun retry() = Unit\n"
        val source = projectFile(CITY_SEARCH_SOURCE, content)
        writeModel(content)
        val editorManager = checkNotNull(manager)
        val split =
            DumbModeTestUtils.computeInDumbModeSynchronously(
                project,
                ThrowableComputable<TextEditorWithPreview, Throwable> {
                    assertTrue(DumbService.isDumb(project))
                    editorManager.openFile(source, true)
                    val editor = uniqueSplit(editorManager, source)
                    editorManager.setSelectedEditor(source, "actron.weather.city-search")
                    val preview = editor.previewEditor
                    val header = (preview.component as JPanel).components.filterIsInstance<JPanel>().single()
                    header.components
                        .filterIsInstance<JButton>()
                        .single { it.text == "Refresh" }
                        .doClick(0)
                    val diagram = preview.preferredFocusedComponent as DiagramPanel
                    click(diagram, parallelMidpoints().getValue("transition:9"))
                    assertEquals(2, editor.editor.caretModel.logicalPosition.line)
                    editor
                },
            )

        editorManager.waitForAsyncUpdateOnDumbModeFinished()
        editorManager.openFile(source, true)
        assertSame(split, uniqueSplit(editorManager, source))
    }

    private fun uniqueSplit(
        manager: FileEditorManagerImpl,
        file: VirtualFile,
    ): TextEditorWithPreview {
        val (editors, providers) = manager.getEditorsWithProviders(file).let { checkNotNull(it.first) to checkNotNull(it.second) }
        val ids = providers.map { checkNotNull(checkNotNull(it).editorTypeId) }
        assertEquals("One Actron provider in $ids", 1, ids.count { it == "actron.weather.city-search" })
        val index = ids.indexOf("actron.weather.city-search")
        assertTrue(ids.take(index).any { it == "text-editor" || it == "android-source-code" })
        val split = editors[index] as TextEditorWithPreview
        assertEquals("Actron Split", split.name)
        assertEquals(1, editors.count { checkNotNull(it).name == "Actron Split" })
        return split
    }

    private fun writeModel(
        content: String,
        retryLine: Int = 6,
        observed: String = "[]",
    ): VirtualFile {
        val export = "examples/weather/debugTools/build/city-search-preview/city-search.actron.json"
        val model =
            """
            {"format":1,"definition":"city-search","version":"19","model":{
              "states":[{"id":"Error"},{"id":"QueryChanged"}],"transitions":[
               {"id":"transition:9","source":"Error","target":"QueryChanged","trigger":"action:ChangeQuery"},
               {"id":"transition:10","source":"Error","target":"QueryChanged","trigger":"action:Retry"}]},
              "coverage":{"coveredTransitions":$observed},
              "sources":{"transition:9":{"path":"$CITY_SEARCH_SOURCE","line":3},"transition:10":{"path":"$CITY_SEARCH_SOURCE","line":$retryLine}}}
            """.trimIndent()
        val file = projectFile(export, model)
        projectFile("$export.sources.txt", "actron-source-map-v1\n${digest(model)}\n$CITY_SEARCH_SOURCE\t${digest(content)}\n")
        return file
    }

    private fun parallelMidpoints(): Map<String, Point> {
        val nodes = listOf("Error", "QueryChanged")
        val edges = listOf(DiagramEdge("transition:9", nodes[0], nodes[1], "action:ChangeQuery"), DiagramEdge("transition:10", nodes[0], nodes[1], "action:Retry"))
        val bounds = listOf(Rectangle(30, 40, 160, 50), Rectangle(250, 40, 160, 50))
        return diagramRoutes(nodes, edges) { bounds[it] }.associate { it.id to it.midpoint() }
    }

    private fun click(
        panel: DiagramPanel,
        point: Point,
    ) {
        panel.dispatchEvent(MouseEvent(panel, MouseEvent.MOUSE_CLICKED, 1, 0, point.x, point.y, 2, false, MouseEvent.BUTTON1))
    }

    private fun projectFile(
        relative: String,
        content: String,
    ): VirtualFile {
        val base = checkNotNull(project.basePath)
        val local = LocalFileSystem.getInstance()
        val root = checkNotNull(local.findFileByPath(base) ?: local.refreshAndFindFileByPath(base))
        val fixture =
            WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                val components = relative.split('/')
                val parent =
                    components.dropLast(1).fold(root) { folder, name ->
                        folder.findChild(name) ?: folder.createChildDirectory(this, name)
                    }
                val name = components.last()
                val virtual = parent.findChild(name) ?: parent.createChildData(this, name)
                val documents = FileDocumentManager.getInstance()
                val document = checkNotNull(documents.getDocument(virtual))
                if (document.text != content) document.setText(content)
                documents.saveDocument(document)
                PsiDocumentManager.getInstance(project).commitDocument(document)
                assertEquals("Loaded fixture $relative", content, document.text)
                virtual
            }
        return checkNotNull(fixture)
    }

    /** Do not leak unsaved edits into the next test's project/VFS refresh. */
    private fun withUnsavedChange(
        document: Document,
        text: String,
        check: () -> Unit,
    ) {
        val documents = FileDocumentManager.getInstance()
        val original = document.text
        try {
            WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, text) }
            check()
        } finally {
            WriteCommandAction.runWriteCommandAction(project) {
                documents.reloadFromDisk(document)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            assertEquals("Restored fixture", original, document.text)
        }
    }

    private fun digest(value: String): String = checkNotNull(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())))
}
