package actron.ide

import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CitySearchSplitEditorProviderTest : BasePlatformTestCase() {
    fun testProviderKeepsTheDefaultEditorAndRejectsAnUnrelatedSource() {
        val unrelated = checkNotNull(myFixture.configureByText("CitySearchMachine.kt", "fun unrelated() = Unit"))
        val provider = CitySearchSplitEditorProvider()

        assertEquals(FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR, provider.policy)
        assertFalse(provider.accept(project, checkNotNull(unrelated.virtualFile)))
    }

    fun testNativeCompositeUsesTheRealKotlinEditorAndShowsTheTwoPaneLayout() {
        val file = checkNotNull(myFixture.configureByText("CitySearchMachine.kt", "fun sample() = Unit"))
        val source = checkNotNull(file.virtualFile)
        val provider = CitySearchSplitEditorProvider()
        val editor = provider.createEditor(project, source) as TextEditorWithPreview
        try {
            assertEquals(source, editor.textEditor.file)
            assertEquals("fun sample() = Unit", editor.editor.document.text)
            assertEquals("City Search graph", editor.previewEditor.name)
            assertNotNull(editor.component)
            assertEquals(TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW, editor.getLayout())
        } finally {
            provider.disposeEditor(editor)
        }
    }
}
