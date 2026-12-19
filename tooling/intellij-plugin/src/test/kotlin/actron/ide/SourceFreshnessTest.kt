package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.security.MessageDigest
import java.util.HexFormat

class SourceFreshnessTest : BasePlatformTestCase() {
    private val path = "src/Search.kt"
    private val content = "fun retry() = Unit\nfun changeQuery() = Unit\n"
    private val modelText = """{"format":1,"model":{}}"""

    fun testUnsavedSourceEditInvalidatesBothLocationsAndRestoringTheTextRestoresNavigation() {
        val file = checkNotNull(myFixture.addFileToProject(path, content).virtualFile)
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        val model = EditorFactory.getInstance().createDocument(modelText)
        val stamp = EditorFactory.getInstance().createDocument(sidecar())
        val freshness = checkNotNull(SourceFreshness.read(stamp, model))
        assertTrue(freshness.contains(path, document, 1))
        assertTrue(freshness.contains(path, document, 2))

        val added = "// Unsaved edit\n"
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, added) }
        assertEquals(content, file.contentsToByteArray().decodeToString())
        assertFalse(freshness.contains(path, document, 1))
        assertFalse(freshness.contains(path, document, 2))

        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(0, added.length) }
        assertTrue(freshness.contains(path, document, 1))
        assertTrue(freshness.contains(path, document, 2))
        assertFalse(freshness.contains(path, document, 4))
        assertFalse(freshness.contains("src/Other.kt", document, 1))
    }

    fun testLegacyParallelEdgeMappingsRemainModelOnly() {
        val file =
            myFixture.configureByText(
                "legacy.actron.json",
                """
                {"format":1,"model":{"states":[{"id":"idle"},{"id":"loading"}],"transitions":[
                  {"id":"transition:0","source":"idle","target":"loading","trigger":"Retry"},
                  {"id":"transition:1","source":"idle","target":"loading","trigger":"ChangeQuery"}]},
                  "sources":{"transition:0":{"path":"src/Search.kt","line":1},"transition:1":{"path":"src/Search.kt","line":2}}}
                """.trimIndent(),
            ) as JsonFile

        val retry = "transition:0"
        val change = "transition:1"
        assertEquals(SourceNavigation.Unverified, ActronModel.source(project, file, retry) { error("Unstamped source jump") })
        assertEquals(SourceNavigation.Unverified, ActronModel.source(project, file, change) { error("Unstamped source jump") })
        assertEquals(retry, ActronModel.declarations(file, retry).single().value)
        assertEquals(change, ActronModel.declarations(file, change).single().value)
        assertEquals(SourceNavigation.Unmapped, ActronModel.source(project, file, "state:idle") { error("Unmapped source jump") })
    }

    fun testRenderedIdsCannotResolveAgainstACommittedReorderedModelUntilRefresh() {
        val original =
            """
            {"format":1,"model":{"states":[{"id":"idle"},{"id":"loading"}],"transitions":[
              {"id":"transition:0","source":"idle","target":"loading","trigger":"Retry"},
              {"id":"transition:1","source":"idle","target":"loading","trigger":"ChangeQuery"}]}}
            """.trimIndent()
        val file = myFixture.configureByText("parallel.actron.json", original) as JsonFile
        val context = checkNotNull(RenderedModel.capture(file))
        val document = myFixture.editor.document
        assertEquals(listOf("Retry", "ChangeQuery"), displayedTriggers(checkNotNull(context.current())))

        val reordered = original.replace("Retry", "TemporaryName").replace("ChangeQuery", "Retry").replace("TemporaryName", "ChangeQuery")
        WriteCommandAction.runWriteCommandAction(project) { document.setText(reordered) }
        assertNull(context.current())
        PsiDocumentManager.getInstance(project).commitDocument(document)
        assertNull(context.current())

        val refreshed = checkNotNull(RenderedModel.capture(file))
        assertEquals(listOf("ChangeQuery", "Retry"), displayedTriggers(checkNotNull(refreshed.current())))
        assertEquals("transition:1", ActronModel.declarations(file, "transition:1").single().value)
    }

    private fun displayedTriggers(file: JsonFile): List<String> =
        buildList {
            ActronModel.withModel(file) { model ->
                ActronModel.objects(model, "transitions").forEach { transition ->
                    ActronModel.text(transition, "trigger") { add(it) }
                }
            }
        }

    fun testModelMismatchAndDuplicatePathsAreNeverVerified() {
        val editors = EditorFactory.getInstance()
        val model = editors.createDocument(modelText)
        val otherModel = editors.createDocument("$modelText ")
        assertNull(SourceFreshness.read(editors.createDocument(sidecar()), otherModel))
        assertNull(SourceFreshness.read(editors.createDocument(sidecar() + "$path\t${digest(content)}\n"), model))
    }

    private fun sidecar() = "actron-source-map-v1\n${digest(modelText)}\n$path\t${digest(content)}\n"

    private fun digest(value: String) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))
}
