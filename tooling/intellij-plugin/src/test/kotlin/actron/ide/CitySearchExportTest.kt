package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CitySearchExportTest : BasePlatformTestCase() {
    fun testOnlyTheIntendedDefinitionAndVersionAreAcceptedForTheSourceEntryPoint() {
        val wrongModel = json("some-other-machine", "19")
        assertFalse(withCitySearchExport(wrongModel) { error("Another model must not be used for City Search") })
        val wrongVersion = json("city-search", "18")
        assertFalse(withCitySearchExport(wrongVersion) { error("Stale machine version must not be used") })
        val current = json("city-search", "19")
        assertTrue(withCitySearchExport(current) { assertSame(current, it) })
    }

    private fun json(
        definition: String,
        version: String,
    ): JsonFile =
        myFixture.configureByText(
            "city-search.actron.json",
            """{"format":1,"definition":"$definition","version":"$version","model":{"states":[{"id":"Error"}]}}""",
        ) as JsonFile
}
