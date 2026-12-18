package com.laud.localtranscript

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app's side of the keyboard: getting it set up, and the permission hand-off from the keyboard. */
@RunWith(AndroidJUnit4::class)
class MainActivityKeyboardSetupTest {

    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val ctx = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun tearDown() {
        if (device.currentPackageName == "com.android.settings") device.pressBack()
        scenario?.close()
        device.pressHome()
    }

    @Test
    fun setUpKeyboardOpensTheSystemKeyboardSettings() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        device.wait(Until.findObject(By.res(ctx.packageName, "btnKeyboard")), 20_000)!!.click()
        assertTrue("keyboard settings did not open",
            device.wait(Until.hasObject(By.pkg("com.android.settings")), 20_000))
    }

    @Test
    fun openedByTheKeyboardWithPermissionAlreadyGrantedItJustShowsTheApp() {
        val intent = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_REQUEST_MICROPHONE, true)
        scenario = ActivityScenario.launch(intent)
        assertTrue(device.wait(Until.hasObject(By.res(ctx.packageName, "btnRecord")), 20_000))
        assertTrue("no permission dialog expected",
            !device.hasObject(By.pkg("com.google.android.permissioncontroller")) &&
            !device.hasObject(By.pkg("com.android.permissioncontroller")))
    }

    private fun status(): String {
        var t = ""
        scenario!!.onActivity { t = it.findViewById<android.widget.TextView>(R.id.status).text.toString() }
        return t
    }

    private fun awaitStatus(what: String, ok: (String) -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) { if (ok(status())) return; Thread.sleep(200) }
        org.junit.Assert.fail("$what; status='${status()}'")
    }

    @Test
    fun openedByTheKeyboardWithoutPermissionItAsksAndSaysToGoBack() {
        // The OS already granted the mic, so the request is answered "granted" at once, with no dialog.
        TranscriptInputMethodService.micGranted = { false }
        try {
            val intent = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_REQUEST_MICROPHONE, true)
            scenario = ActivityScenario.launch(intent)
            awaitStatus("did not tell the user to go back to the keyboard") { it.contains("go back") }
        } finally {
            TranscriptInputMethodService.micGranted = TranscriptInputMethodService.defaultMicGranted
        }
    }

    @Test
    fun whenTheAppIsAlreadyOpenTheKeyboardsRequestStillAsks() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        TranscriptInputMethodService.micGranted = { false }
        try {
            // What the keyboard sends when the app is already on screen.
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_REQUEST_MICROPHONE, true))
            awaitStatus("did not tell the user to go back to the keyboard") { it.contains("go back") }
        } finally {
            TranscriptInputMethodService.micGranted = TranscriptInputMethodService.defaultMicGranted
        }
    }

    @Test
    fun aDeniedRequestFromTheKeyboardSaysThePermissionIsRequired() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // Denial needs a person to tap "Don't allow"; deliver the system's answer the way Android does.
        scenario!!.onActivity {
            it.onRequestPermissionsResult(2, arrayOf(android.Manifest.permission.RECORD_AUDIO),
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        }
        awaitStatus("no denial message") { it == "Microphone permission is required" }
    }
}
