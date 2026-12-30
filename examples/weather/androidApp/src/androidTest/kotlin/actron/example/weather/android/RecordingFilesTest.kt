package actron.example.weather.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern

/** End-to-end SAF tests: no intercepted intents, fake picker, or direct app-state injection. */
class RecordingFilesTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val timeout = 10_000L

    private fun awaitDocumentsUi() {
        // AOSP and Google APIs emulator images ship different DocumentsUI packages.
        val picker = By.pkg(Pattern.compile("com\\.(android|google\\.android)\\.documentsui"))
        val appeared: Boolean = device.wait(Until.hasObject(picker), timeout)
        if (!appeared) {
            val hierarchy = java.io.ByteArrayOutputStream()
            device.dumpWindowHierarchy(hierarchy)
            throw AssertionError("System document picker did not appear; foreground=${device.currentPackageName}; hierarchy=$hierarchy")
        }
    }

    private fun enableInspector() {
        compose.onNodeWithTag("debug-settings").performClick()
        compose.onNodeWithTag("debug-panel-switch").performClick()
        compose.onNodeWithTag("debug-settings-done").performClick()
    }

    private fun awaitAppNode(tag: String) {
        // DocumentsUI can still own the window; saving also keeps controls disabled until IO ends.
        compose.waitUntil(timeoutMillis = timeout, condition = {
            compose
                .onAllNodes(matcher = hasTestTag(testTag = tag) and isEnabled())
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        })
    }

    private fun downloads() {
        if (device.hasObject(By.desc("Show roots"))) device.findObject(By.desc("Show roots")).click()
        val label = By.text("Downloads")
        if (device.wait(Until.hasObject(label), 2000)) device.findObject(label).click()
    }

    @Test fun saveOpenAndCancelThroughSystemDocumentsUi() {
        enableInspector()
        val name = "actron-e2e-${System.nanoTime()}.json"
        compose.onNodeWithTag("recording-save").performClick()
        compose.onNodeWithTag("recording-share-preview").assertExists()
        compose.onNodeWithTag("recording-share-confirm").performClick()
        awaitDocumentsUi()
        downloads()
        checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), timeout)).text = name
        checkNotNull(device.wait(Until.findObject(By.text(Pattern.compile("(?i)save"))), timeout)).click()
        awaitAppNode(tag = "recording-open")
        compose.onNodeWithTag("recording-open").performClick()
        awaitDocumentsUi()
        downloads()
        checkNotNull(device.wait(Until.findObject(By.text(name)), timeout)).click()
        awaitAppNode(tag = "recording-close")
        compose.onNodeWithTag("history-live").assertDoesNotExist()
        compose.onNodeWithTag("history-continue").assertDoesNotExist()
        compose.onNodeWithTag("recording-open").performClick()
        awaitDocumentsUi()
        device.pressBack()
        awaitAppNode(tag = "recording-close")
        compose.onNodeWithTag("recording-close").assertExists().performClick()
        compose.onNodeWithTag("history-live").assertExists()
        compose.onNodeWithTag("recording-save").performClick()
        compose.onNodeWithTag("recording-share-preview").assertExists()
        compose.onNodeWithTag("recording-share-confirm").performClick()
        awaitDocumentsUi()
        device.pressBack()
        awaitAppNode(tag = "recording-save")
        compose.onNodeWithTag("recording-save").assertIsEnabled()
    }

    /** Enabled only by the Desktop-driven emulator check, not by ordinary device runs. */
    @Test
    fun sendsImportedRedactedCopyToThePairedDesktop() {
        val args: android.os.Bundle = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("actronUsbE2e") == "true")
        val code = requireNotNull(args.getString("actronUsbPairing"))
        val encoded = requireNotNull(args.getString("actronUsbFixture"))
        check(encoded.length in 1..32_000)
        val raw: ByteArray = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        val resolver: android.content.ContentResolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val name = "actron-usb-${System.nanoTime()}.json"
        val values =
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            }
        val uri = checkNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { stream: java.io.OutputStream -> stream.write(raw) }
            reportUsbStage("fixture-created")
            enableInspector()
            compose.onNodeWithTag("recording-open").performClick()
            awaitDocumentsUi()
            downloads()
            checkNotNull(device.wait(Until.findObject(By.text(name)), timeout)).click()
            awaitAppNode(tag = "recording-close")
            reportUsbStage("file-imported")
            compose.onNodeWithTag("recording-save").performClick()
            compose.onNodeWithTag("recording-share-preview").assertExists()
            reportUsbStage("preview-open")
            compose.onNodeWithTag("usb-share-pairing").assertIsDisplayed().performTextInput(code)
            reportUsbStage("pairing-entered")
            compose
                .onNodeWithTag("usb-share-send")
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            reportUsbStage("send-clicked")
            val written = "Bytes written locally. Check the Desktop viewer to confirm receipt."
            compose.waitUntil(timeoutMillis = timeout) { compose.onAllNodesWithText(written).fetchSemanticsNodes().isNotEmpty() }
            val evidence = android.os.Bundle().apply { putString("actronUsbResult", "confirmed-write") }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, evidence)
        } finally {
            resolver.delete(uri, "", emptyArray())
        }
    }

    private fun reportUsbStage(stage: String) {
        val evidence = android.os.Bundle().apply { putString("actronUsbStage", stage) }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, evidence)
    }

    @Test fun incompatibleFileIsRejectedThroughTheSystemPicker() {
        enableInspector()
        val resolver: android.content.ContentResolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val name = "actron-invalid-${System.nanoTime()}.json"
        val values =
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            }
        val uri = checkNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { stream: java.io.OutputStream ->
                stream.write("""{"schema":"actron.weather.display/3","entries":[],"format":99,"definitions":[],"metadata":{"projectName":"Weather","exportedAt":"2026-10-20T00:00:00Z"}}""".toByteArray())
            }
            compose.onNodeWithTag("recording-open").performClick()
            awaitDocumentsUi()
            downloads()
            checkNotNull(device.wait(Until.findObject(By.text(name)), timeout)).click()
            awaitAppNode(tag = "recording-error")
            compose.onNodeWithText("OK").performClick()
            compose.onNodeWithTag("recording-close").assertDoesNotExist()
            compose.onNodeWithTag("history-live").assertExists()
        } finally {
            resolver.delete(uri, "", emptyArray())
        }
    }
}
