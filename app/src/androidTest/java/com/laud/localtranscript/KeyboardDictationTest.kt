package com.laud.localtranscript

import android.content.Context
import android.content.Intent
import android.text.Spannable
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * End-to-end tests of Transcript as a voice keyboard: the real input method, selected through the system,
 * dictating with the real Vosk model into a real EditText in another window. Keys are tapped through
 * UI Automator in the keyboard's own window.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardDictationTest {

    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    private val pkg = "com.laud.localtranscript"
    private val imeId = "$pkg/.TranscriptInputMethodService"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val ctx: Context = instrumentation.targetContext
    private lateinit var previousIme: String
    private lateinit var scenario: ActivityScenario<TestFieldActivity>
    private lateinit var fakeMic: MainActivityTest.DeadLeftMicPlayingSpeech

    private val spoken = listOf("quick", "brown", "fox", "lazy", "dog")

    private fun shell(cmd: String): String = device.executeShellCommand(cmd).trim()
    private fun currentIme() = shell("settings get secure default_input_method")

    private fun speechFixture(): ShortArray {
        val bytes = instrumentation.context.assets.open("speech-16k-mono.raw").readBytes()
        return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    @Before
    fun setUp() {
        previousIme = currentIme()
        assertNotEquals("test must start from another keyboard", imeId, previousIme)
        fakeMic = MainActivityTest.DeadLeftMicPlayingSpeech(speechFixture())
        MainActivity.pcmSourceFactory = { fakeMic.opened++; fakeMic }
        launchField("")
    }

    @After
    fun tearDown() {
        TranscriptInputMethodService.micGranted = TranscriptInputMethodService.defaultMicGranted
        MainActivity.pcmSourceFactory = MainActivity.defaultPcmSourceFactory
        shell("ime set $previousIme")
        shell("ime disable $imeId")
        scenario.close()
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun launchField(initial: String) {
        if (::scenario.isInitialized) scenario.close()
        scenario = ActivityScenario.launch(
            Intent(ctx, TestFieldActivity::class.java).putExtra(TestFieldActivity.EXTRA_TEXT, initial)
        )
        shell("ime enable $imeId")
        shell("ime set $imeId")
        showKeyboard()
        awaitPanelStatus("keyboard never became ready", 300_000) { it.startsWith("Ready") }
    }

    /** Switching keyboards leaves none on screen until the field asks again, as when the user taps it. */
    private fun showKeyboard() {
        scenario.onActivity {
            val field = it.findViewById<EditText>(R.id.field)
            field.requestFocus()
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun fieldText(): String {
        var t = ""
        scenario.onActivity { t = it.findViewById<EditText>(R.id.field).text.toString() }
        return t
    }

    private fun fieldIsComposing(): Boolean {
        var composing = false
        scenario.onActivity {
            val text = it.findViewById<EditText>(R.id.field).text as Spannable
            composing = BaseInputConnection.getComposingSpanStart(text) >= 0
        }
        return composing
    }

    private fun key(name: String): UiObject2 =
        device.wait(Until.findObject(By.res(pkg, name)), 20_000) ?: throw AssertionError("keyboard key $name not on screen")

    private fun panelStatus(): String = device.findObject(By.res(pkg, "imeStatus"))?.text ?: ""

    private fun awaitPanelStatus(what: String, timeoutMs: Long = 20_000, ok: (String) -> Boolean) =
        await(what, timeoutMs) { ok(panelStatus()) }

    private fun await(what: String, timeoutMs: Long = 20_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            device.findObject(By.text("Wait"))?.takeIf { device.hasObject(By.textContains("isn't responding")) }?.click()
            Thread.sleep(200)
        }
        if (!ok()) fail("$what; field='${fieldText()}' status='${panelStatus()}' ime='${currentIme()}' opened=${fakeMic.opened}")
    }

    // ---- tests ---------------------------------------------------------------------------------

    @Test
    fun theKeyboardIsAVoiceInputMethodTheSystemKnows() {
        val list = shell("ime list -a -s")
        assertTrue("not registered: $list", imeId in list)
    }

    @Test
    fun dictationTypesIntoTheFieldAndTheOldKeyboardReturnsAfterStop() {
        key("imeRecord").click()
        awaitPanelStatus("did not start listening") { it.contains("Listening") }
        var sawComposing = false
        await("no words reached the field", 120_000) {
            sawComposing = sawComposing || fieldIsComposing()
            "dog" in fieldText().lowercase()
        }
        assertTrue("in-flight words were never shown as composing text", sawComposing)
        key("imeRecord").click()
        await("previous keyboard did not come back") { currentIme() == previousIme }
        val text = fieldText()
        assertTrue("got '$text'", spoken.count { it in text.lowercase() } >= 4)
        assertTrue("first word should be capitalized: '$text'", text.first().isUpperCase())
        assertEquals(1, fakeMic.opened)
        assertEquals("stop must close the mic", -1, fakeMic.read(ShortArray(2)))
    }

    @Test
    fun dictationAfterTypedTextIsSeparatedByASpace() {
        launchField("Note to self:")
        key("imeRecord").click()
        await("no words reached the field", 120_000) { "fox" in fieldText().lowercase() }
        key("imeRecord").click()
        await("previous keyboard did not come back") { currentIme() == previousIme }
        assertTrue("got '${fieldText()}'", fieldText().startsWith("Note to self: "))
    }

    @Test
    fun backspaceDeletesTheCharacterBeforeTheCursor() {
        launchField("abc")
        key("imeBackspace").click()
        await("backspace did nothing") { fieldText() == "ab" }
    }

    @Test
    fun holdingBackspaceKeepsDeleting() {
        launchField("a".repeat(40))
        // A swipe that never moves is a press held in place: 300 steps of ~5 ms ≈ 1.5 s.
        val c = key("imeBackspace").visibleCenter
        device.swipe(c.x, c.y, c.x, c.y, 300)
        await("holding backspace deleted only one character") { fieldText().length < 38 }
    }

    @Test
    fun theKeyboardKeySwitchesBackAndDropsTheTake() {
        launchField("Hi")
        key("imeRecord").click()
        awaitPanelStatus("did not start listening") { it.contains("Listening") }
        key("imeKeyboard").click()
        await("previous keyboard did not come back") { currentIme() == previousIme }
        Thread.sleep(3_000) // anything the abandoned take still had must not reach the field
        assertEquals("Hi", fieldText())
        assertEquals("leaving must close the mic", -1, fakeMic.read(ShortArray(2)))
    }

    @Test
    fun withoutMicPermissionTheMicKeyOpensTheApp() {
        TranscriptInputMethodService.micGranted = { false }
        // Re-show the panel so it re-checks the permission.
        shell("ime set $previousIme")
        shell("ime set $imeId")
        showKeyboard()
        awaitPanelStatus("no permission notice") { it.contains("permission", ignoreCase = true) }
        key("imeRecord").click()
        assertTrue("app did not open", device.wait(Until.hasObject(By.res(pkg, "btnRecord")), 20_000))
        assertEquals(0, fakeMic.opened)
        device.pressBack() // close the app screen the keyboard opened, so later tests start clean
    }

    @Test
    fun aMicThatCannotOpenShowsAnErrorAndTheKeyboardStaysReady() {
        launchField("Hi")
        MainActivity.pcmSourceFactory = { throw java.io.IOException("Microphone might be already in use.") }
        key("imeRecord").click()
        awaitPanelStatus("no mic error shown") { it.startsWith("Mic error") && it.contains("already in use") }
        assertEquals("Hi", fieldText())
        assertEquals(imeId, currentIme())
        // The keyboard is not stuck: with a working mic the next tap listens.
        MainActivity.pcmSourceFactory = { fakeMic.opened++; fakeMic }
        key("imeRecord").click()
        awaitPanelStatus("did not listen after the error") { it.contains("Listening") }
    }

    @Test
    fun aMicThatFailsMidTakeShowsAnErrorClosesTheMicAndKeepsThePanel() {
        val failing = object : com.laud.localtranscript.audio.PcmSource {
            @Volatile var closed = false
            override fun read(buffer: ShortArray): Int {
                if (closed) return -1
                Thread.sleep(300)
                throw java.io.IOException("Microphone read failed (-3)")
            }
            override fun close() { closed = true }
        }
        MainActivity.pcmSourceFactory = { failing }
        key("imeRecord").click()
        awaitPanelStatus("no mic error shown") { it.startsWith("Mic error") && it.contains("-3") }
        assertTrue("mic must be closed after an error", failing.closed)
        assertEquals("the keyboard must stay up so the user can retry", imeId, currentIme())
    }
}
