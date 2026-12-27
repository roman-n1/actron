package actron.example.weather.app.debug

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class OfflineWeatherTypedExportUiTest {
    @Test
    fun testerOptsInPreviewsCancelsAndSavesExactSelectedLoadingAfterSuccess() {
        val property = "actron.weather.qaTypedExportReceipt"
        val keep = System.getProperties().containsKey(property)
        val file: Path = if (keep) Path.of(requireNotNull(System.getProperty(property))) else Files.createTempFile("actron-qa-ui-", ".json")
        try {
            val files = LocalSelection(file)
            runComposeUiTest {
                setContent { MaterialTheme { OfflineWeatherDemoWindow(files) } }
                onNodeWithText("Start demo").performClick()
                onNodeWithText("Preview typed recording").assertDoesNotExist()
                onNodeWithText("Stop demo").performClick()

                onNodeWithText("Start QA typed recording").performClick()
                onNodeWithText("Request viewer").performClick()
                onNodeWithText("Allow viewer").performClick()
                onNodeWithText("Run synthetic search").performClick()
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodes(hasText("Preview typed recording") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Requests: 1").fetchSemanticsNodes().isNotEmpty() }

                onNodeWithText("Preview typed recording").performClick()
                onNodeWithTag("qa-typed-selected").assertTextContains("Loading", substring = true)
                runOnIdle { assertEquals(0, files.writes) }
                onNodeWithText("Cancel typed export").performClick()
                runOnIdle { assertEquals(0, files.writes) }
                onNodeWithText("Preview typed recording").performClick()
                runOnIdle { files.cancelNext = true }
                onNodeWithText("Choose local file and save").performClick()
                onNodeWithText("Local save cancelled").assertExists()
                runOnIdle { assertEquals(0, files.writes) }
                onNodeWithText("Preview typed recording").performClick()
                onNodeWithText("Complete fake response").performClick()
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Success · skipped:", substring = true).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithTag("qa-typed-selected").assertTextContains("Loading", substring = true)
                onNodeWithText("Choose local file and save").performClick()
                onNodeWithText("Typed recording saved locally").assertExists()
                runOnIdle { assertEquals(1, files.writes) }
                onNodeWithText("Stop demo").performClick()
            }
            val report = WeatherDeveloperReplayHost.inspect(arrayOf(file.toString()))
            assertEquals("city-search", report.getValue("definition").jsonPrimitive.content)
            assertEquals("19", report.getValue("version").jsonPrimitive.content)
            val steps = report.getValue("steps").jsonArray
            val last = steps.last().jsonObject
            assertEquals(
                "Loading",
                last
                    .getValue("after")
                    .jsonObject
                    .getValue("phase")
                    .jsonPrimitive.content,
            )
            val check =
                report
                    .getValue("checks")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("city-search-app", check.getValue("label").jsonPrimitive.content)
            val status = check.getValue("status").jsonPrimitive.content
            if (status == "diverged") {
                // Only owner-projected phases, stable comparison category codes and input/outcome
                // labels; never the typed recording or private ReplayMismatch description.
                val position = check.getValue("position").jsonPrimitive.content
                val categories = check.getValue("categories").jsonArray
                val recordedOutcome = check.getValue("recorded_outcome").jsonPrimitive.content
                val actualOutcome = check.getValue("actual_outcome").jsonPrimitive.content
                assertEquals("matched", status, "steps=${steps.size}, position=$position, categories=$categories, recorded=$recordedOutcome, actual=$actualOutcome")
            }
            assertEquals("matched", status)
            assertEquals(steps.size.toString(), check.getValue("count").jsonPrimitive.content)
            val projected = report.toString()
            assertFalse(projected.contains("Success") || projected.contains("Synthetic city") || projected.contains("regression"))
        } finally {
            if (!keep) Files.deleteIfExists(file)
        }
    }

    /** Test-controlled local choice, same save byte argument as the real desktop file dialog. */
    private class LocalSelection(
        private val chosen: Path,
    ) : HistoryFiles {
        var writes = 0
            private set
        var cancelNext = false

        override fun open(result: (HistoryFileResult) -> Unit) = error("Typed QA export never opens a file")

        override fun save(
            name: String,
            bytes: ByteArray,
            result: (HistoryFileResult) -> Unit,
        ) {
            assertEquals(PreparedTypedSearchExport.FILE_NAME, name)
            if (cancelNext) {
                cancelNext = false
                result(HistoryFileResult.Cancelled)
                return
            }
            writes++
            Files.write(chosen, bytes)
            result(HistoryFileResult.Saved)
        }
    }
}
