package com.laud.localtranscript

import android.content.ClipboardManager
import android.content.Context
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.laud.localtranscript.audio.PcmSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * End-to-end UI tests: real app, real Vosk model, scripted "microphone" that reproduces the Pixel 9 fault
 * (dead left mic, speech on the right). Buttons are pressed with real taps through UI Automator.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    private val pkg = "com.laud.localtranscript"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val ctx: Context = instrumentation.targetContext
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var fakeMic: DeadLeftMicPlayingSpeech

    /** Plays the speech fixture on the right channel at 4x real time, then near-silence until closed. */
    class DeadLeftMicPlayingSpeech(private val speech: ShortArray) : PcmSource {
        @Volatile private var closed = false
        private var pos = 0
        @Volatile var opened = 0
        /** Simulates a recognizer that is still busy when Stop is pressed: the final result arrives this late. */
        @Volatile var closeDelayMs = 0L
        override fun read(buffer: ShortArray): Int {
            if (closed) { Thread.sleep(closeDelayMs); return -1 }
            val frames = buffer.size / 2
            for (f in 0 until frames) {
                buffer[2 * f] = ((f % 7) - 3).toShort()
                buffer[2 * f + 1] = if (pos < speech.size) speech[pos++] else 0
            }
            Thread.sleep(frames * 1000L / 16000 / 4)
            return frames * 2
        }
        override fun close() { closed = true }
    }

    private fun speechFixture(): ShortArray {
        val bytes = instrumentation.context.assets.open("speech-16k-mono.raw").readBytes()
        return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    @Before
    fun setUp() {
        ctx.getSharedPreferences("transcript", Context.MODE_PRIVATE).edit().clear().commit()
        fakeMic = DeadLeftMicPlayingSpeech(speechFixture())
        MainActivity.pcmSourceFactory = { fakeMic.opened++; fakeMic }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitText(R.id.status, "model never finished loading", 300_000) { it.startsWith("Ready") }
    }

    @After
    fun tearDown() {
        scenario.close()
        MainActivity.pcmSourceFactory = MainActivity.defaultPcmSourceFactory
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** Slow test devices (emulators) can pop "X isn't responding" over the app; keep waiting instead. */
    private fun dismissNotRespondingDialog() {
        device.findObject(By.text("Wait"))?.takeIf { device.hasObject(By.textContains("isn't responding")) }?.click()
    }

    /** Reads a view's text from the activity (an empty TextView has zero height, which UI Automator skips). */
    private fun text(id: Int): String {
        var t = ""
        scenario.onActivity { t = it.findViewById<TextView>(id).text.toString() }
        return t
    }

    private fun awaitText(id: Int, what: String, timeoutMs: Long = 20_000, ok: (String) -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (ok(text(id))) return
            dismissNotRespondingDialog()
            Thread.sleep(200)
        }
        if (!ok(text(id))) {
            ctx.getExternalFilesDir(null)?.let { device.takeScreenshot(java.io.File(it, "failure.png")) }
        }
        if (!ok(text(id))) fail("$what; status='${text(R.id.status)}' button='${text(R.id.btnRecord)}' " +
            "transcript='${text(R.id.transcript)}' opened=${fakeMic.opened}")
    }

    /**
     * A real touch at the button's on-screen centre. Located via the activity rather than UI Automator, because
     * system overlays (clipboard preview, "not responding") make UI Automator search their window instead.
     */
    private fun tap(resId: String) {
        dismissNotRespondingDialog()
        val id = ctx.resources.getIdentifier(resId, "id", pkg)
        val loc = IntArray(2)
        var w = 0; var h = 0
        scenario.onActivity { a -> a.findViewById<android.view.View>(id).let { it.getLocationOnScreen(loc); w = it.width; h = it.height } }
        assertTrue("button $resId has no size", w > 0 && h > 0)
        device.click(loc[0] + w / 2, loc[1] + h / 2)
    }

    private fun savedText() = ctx.getSharedPreferences("transcript", Context.MODE_PRIVATE).getString("text", "") ?: ""

    private fun startListening() {
        tap("btnRecord")
        awaitText(R.id.btnRecord, "did not start listening") { it == "Stop" }
    }

    private fun stopListening() {
        tap("btnRecord")
        awaitText(R.id.btnRecord, "did not stop") { it == "Start" }
    }

    private val spoken = listOf("quick", "brown", "fox", "lazy", "dog")

    // ---- tests ---------------------------------------------------------------------------------

    @Test
    fun speechOnTheRightChannelOnlyIsTranscribed() {
        startListening()
        assertTrue(text(R.id.status).contains("Listening"))
        // Words arrive while still listening; wait for the end of the sentence before stopping.
        awaitText(R.id.transcript, "no words transcribed", 120_000) { "dog" in it.lowercase() }
        stopListening()
        assertTrue(text(R.id.status).startsWith("Ready"))
        assertEquals(1, fakeMic.opened)
        awaitText(R.id.transcript, "final sentence incomplete") { t -> spoken.count { it in t.lowercase() } >= 4 }
    }

    @Test
    fun stoppingClosesTheMicSoAnotherSessionCanStart() {
        startListening()
        stopListening()
        assertEquals("stop must close the mic source", -1, fakeMic.read(ShortArray(2)))
    }

    private fun transcribeOneSentence() {
        startListening()
        awaitText(R.id.transcript, "no words transcribed", 120_000) { "dog" in it.lowercase() }
        stopListening()
        val end = System.currentTimeMillis() + 20_000
        while ("dog" !in savedText().lowercase() && System.currentTimeMillis() < end) Thread.sleep(200)
        assertTrue("final sentence never committed: '${savedText()}'", "dog" in savedText().lowercase())
    }

    @Test
    fun copyPutsTheTranscriptOnTheClipboard() {
        // Clear rather than set: setting shows Android's clipboard preview popup over the buttons.
        instrumentation.runOnMainSync { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() }
        transcribeOneSentence()
        tap("btnCopy")
        var clip = ""
        val end = System.currentTimeMillis() + 5_000
        while (clip.isEmpty() && System.currentTimeMillis() < end) {
            instrumentation.runOnMainSync {
                clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            }
            Thread.sleep(100)
        }
        assertEquals(savedText().trim(), clip)
    }

    @Test
    fun clearEmptiesTheTranscriptAndWhatIsSaved() {
        transcribeOneSentence()
        tap("btnClear")
        awaitText(R.id.transcript, "transcript not cleared") { it.isEmpty() }
        assertEquals("", savedText())
    }

    @Test
    fun clearRightAfterStopIsNotUndoneByTheLateFinalResult() {
        fakeMic.closeDelayMs = 1_500
        startListening()
        // Stop mid-sentence so the recognizer still holds words that only the final result delivers.
        awaitText(R.id.transcript, "no words transcribed", 120_000) { "fox" in it.lowercase() }
        tap("btnRecord")
        tap("btnClear")
        Thread.sleep(4_000) // the recognizer's final result lands during this wait
        instrumentation.waitForIdleSync()
        assertEquals("", text(R.id.transcript))
        assertEquals("", savedText())
    }

    @Test
    fun aMicThatCannotOpenShowsAnErrorAndStaysStopped() {
        MainActivity.pcmSourceFactory = { throw java.io.IOException("Microphone might be already in use.") }
        tap("btnRecord")
        awaitText(R.id.status, "no mic error shown") { it.startsWith("Mic error") }
        assertTrue(text(R.id.status).contains("already in use"))
        assertEquals("Start", text(R.id.btnRecord))
    }

    @Test
    fun aMicThatFailsMidSessionStopsListeningAndClosesTheMic() {
        val failing = object : PcmSource {
            @Volatile var closed = false
            override fun read(buffer: ShortArray): Int {
                if (closed) return -1
                Thread.sleep(300)
                throw java.io.IOException("Microphone read failed (-3)")
            }
            override fun close() { closed = true }
        }
        MainActivity.pcmSourceFactory = { failing }
        tap("btnRecord")
        awaitText(R.id.btnRecord, "did not stop after the mic failed") { it == "Start" }
        assertTrue("mic must be closed after an error", failing.closed)
    }

    @Test
    fun clearingWhileStillListeningKeepsTheWordsThatFollow() {
        startListening()
        awaitText(R.id.transcript, "no words transcribed", 120_000) { "fox" in it.lowercase() }
        tap("btnClear")
        awaitText(R.id.transcript, "later words were dropped", 120_000) { "dog" in it.lowercase() }
        stopListening()
        assertTrue(text(R.id.transcript).lowercase().contains("dog"))
    }

    @Test
    fun theRealMicrophoneStartsAndStops() {
        MainActivity.pcmSourceFactory = MainActivity.defaultPcmSourceFactory
        startListening()
        assertTrue(text(R.id.status).contains("Listening"))
        Thread.sleep(1_500)
        stopListening()
        assertTrue(text(R.id.status).startsWith("Ready"))
    }

    @Test
    fun copyWithNothingTranscribedLeavesTheClipboardAlone() {
        instrumentation.runOnMainSync { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() }
        tap("btnCopy")
        Thread.sleep(1_000)
        var hasClip = true
        instrumentation.runOnMainSync { hasClip = ctx.getSystemService(ClipboardManager::class.java).hasPrimaryClip() }
        assertEquals(false, hasClip)
    }

    @Test
    fun theTranscriptSurvivesClosingTheApp() {
        scenario.close()
        ctx.getSharedPreferences("transcript", Context.MODE_PRIVATE).edit().putString("text", "Kept from last time.").commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitText(R.id.transcript, "saved transcript not restored") { it == "Kept from last time." }
    }

    @Test
    fun repeatedSessionsDoNotLeakRecognizerMemory() {
        fun nativeMb(): Long {
            Runtime.getRuntime().gc(); Thread.sleep(300)
            return android.os.Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        }
        fun session() {
            fakeMic = DeadLeftMicPlayingSpeech(ShortArray(0))
            startListening(); Thread.sleep(800); stopListening()
            Thread.sleep(1_500) // let the final result (and any cleanup) land
        }
        session() // warm-up: first session allocates one-off buffers
        val before = nativeMb()
        repeat(5) { session() }
        val grown = nativeMb() - before
        // Each leaked recognizer of the bundled model holds ~25 MB of native memory.
        assertTrue("native heap grew $grown MB over 5 sessions", grown < 30)
    }
}
