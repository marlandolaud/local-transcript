package com.laud.localtranscript.dictation

import com.laud.localtranscript.audio.MonoPcmInputStream
import com.laud.localtranscript.audio.PcmSource
import org.json.JSONObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The keyboard pipeline end to end on the JVM: stereo mic → louder-channel stream → real Vosk with the
 * app's bundled model → DictationController → a text field that already holds some typed text.
 * Partials and results are fed exactly as SpeechStreamService would (partial unless acceptWaveForm says a
 * result is ready), so this checks the composing → commit handoff against real recognizer output.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DictationVoskIntegrationTest {

    private lateinit var model: Model
    private lateinit var speech: ShortArray

    @BeforeAll
    fun setUp() {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(System.getProperty("vosk.model") ?: error("vosk.model system property not set"))
        val bytes = javaClass.getResourceAsStream("/speech-16k-mono.raw")!!.readBytes()
        speech = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    @AfterAll
    fun tearDown() = model.close()

    /** Speech on both channels, then the stream ends (the user pressed stop). */
    private class StereoMic(private val mono: ShortArray) : PcmSource {
        private var pos = 0
        override fun read(buffer: ShortArray): Int {
            if (pos >= mono.size) return -1
            val frames = minOf(buffer.size / 2, mono.size - pos)
            for (f in 0 until frames) { buffer[2 * f] = mono[pos + f]; buffer[2 * f + 1] = mono[pos + f] }
            pos += frames
            return frames * 2
        }
        override fun close() { pos = mono.size }
    }

    @Test
    fun `dictated speech lands in the field after the typed text, and the take asks to switch back`() {
        val field = FakeEditor("Note to self:")
        val controller = DictationController(field)
        val id = controller.start()
        var sawComposing = false

        Recognizer(model, 16000f).use { rec ->
            val stream = MonoPcmInputStream(StereoMic(speech))
            val buf = ByteArray(4096)
            while (true) {
                val n = stream.read(buf, 0, buf.size)
                if (n < 0) break
                if (rec.acceptWaveForm(buf, n)) controller.onResult(id, JSONObject(rec.result).optString("text"))
                else controller.onPartial(id, JSONObject(rec.partialResult).optString("partial"))
                sawComposing = sawComposing || field.composing.isNotEmpty()
            }
            controller.stop()
            assertTrue(controller.onFinal(id, JSONObject(rec.finalResult).optString("text")))
        }

        val text = field.text
        assertTrue(sawComposing, "partial words were never shown")
        assertEquals("", field.composing)
        assertTrue(text.startsWith("Note to self: "), "got: '$text'")
        assertTrue(listOf("quick", "brown", "fox", "lazy", "dog").count { it in text.lowercase() } >= 4, "got: '$text'")
        assertEquals(Stage.Idle, controller.stage)
    }
}
