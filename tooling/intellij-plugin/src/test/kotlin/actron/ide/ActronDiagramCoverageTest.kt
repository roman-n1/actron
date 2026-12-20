package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class ActronDiagramCoverageTest : BasePlatformTestCase() {
    fun testOnlyTheExecutedParallelArrowIsMarked() {
        assertEquals(setOf("transition:10"), observed("[10]"))
        assertEquals(setOf("transition:9"), observed("[9]"))
    }

    fun testUnmeasuredAndInvalidSnapshotsDoNotMarkAnyArrows() {
        for (coverage in listOf("[]", "[11]", "[10,11]", "[10,10]", "[\"10\"]", "null")) {
            assertEquals("Unexpected marks for $coverage", emptySet<String>(), observed(coverage))
        }
    }

    private fun observed(coverage: String): Set<String> {
        val file =
            myFixture.configureByText(
                "test.actron.json",
                """{"format":1,"model":{"states":[{"id":"Error"},{"id":"QueryChanged"}],"transitions":[
                    {"id":"transition:9","source":"Error","target":"QueryChanged","trigger":"action:ChangeQuery"},
                    {"id":"transition:10","source":"Error","target":"QueryChanged","trigger":"action:Retry"}
                    ]},"coverage":{"coveredTransitions":$coverage}}""",
            ) as JsonFile
        var result = emptySet<String>()
        assertTrue(ActronModel.withModel(file) { result = readDiagram(file, it).observedTransitions })
        return result
    }
}
