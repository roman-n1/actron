package actron.example.weather.app.debug

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Host markers attest wire checks; only visible Android buttons resolve owner decisions. */
class ProtectedAndroidOwnerUiTest {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device: UiDevice = UiDevice.getInstance(instrumentation)

    @Test
    fun ownerButtonsControlTheProtectedConnection() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("actronOwnerUiE2e") == "true")
        val context: Context = instrumentation.targetContext
        val folder = File(context.filesDir, "actron-protected-owner")
        val activity: Activity =
            instrumentation.startActivitySync(
                Intent(context, ProtectedAndroidOwnerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        try {
            tap("Connect local viewer")
            visible("Allow this viewer?")
            OfflineAndroidOwnerSignal.await(folder, "host-first")
            tap("Cancel viewer")
            tap("Connect local viewer")
            visible("Allow this viewer?")
            tap("Start synthetic search")
            visible("Requests: 1")
            visible("Search: Loading")
            OfflineAndroidOwnerSignal.await(folder, "host-consent")
            tap("Allow viewer")
            tap("Connect local viewer")
            visible("Allow this viewer?")
            OfflineAndroidOwnerSignal.await(folder, "host-again")
            tap("Allow viewer")
            visible("Viewer approved")
            OfflineAndroidOwnerSignal.await(folder, "host-complete")
            tap("Complete synthetic search")
            visible("Search: Success")
            visible("Requests: 1")
            OfflineAndroidOwnerSignal.await(folder, "host-success")
            check(device.pressHome())
            check(device.wait(Until.gone(By.text("Viewer approved")), 10_000))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("actronProtectedOwnerUiResult", "same-request-closed") })
    }

    private fun visible(text: String) = checkNotNull(device.wait(Until.findObject(By.text(text)), 15_000)) { "Missing owner UI: $text" }

    private fun tap(text: String) = visible(text).click()
}
