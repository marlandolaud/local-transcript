package com.laud.localtranscript.audio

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
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Reproduces the Pixel 9 fault end to end with the real recognizer and the app's bundled model:
 * the left channel is a dead mic (faint hiss), the right channel carries the speech.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VoskStereoIntegrationTest {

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

    /** Stereo mic whose left channel is near-silent hiss (like the measured dead mic) and right channel is [right]. */
    private class DeadLeftMic(private val right: ShortArray) : PcmSource {
        private val rng = Random(42)
        private var pos = 0
        override fun read(buffer: ShortArray): Int {
            if (pos >= right.size) return -1
            val frames = minOf(buffer.size / 2, right.size - pos)
            for (f in 0 until frames) {
                buffer[2 * f] = rng.nextInt(-25, 26).toShort()
                buffer[2 * f + 1] = right[pos + f]
            }
            pos += frames
            return frames * 2
        }
        override fun close() { pos = right.size }
    }

    private fun transcribe(stream: InputStream): String = Recognizer(model, 16000f).use { rec ->
        val buf = ByteArray(4096)
        while (true) {
            val n = stream.read(buf, 0, buf.size)
            if (n < 0) break
            rec.acceptWaveForm(buf, n)
        }
        JSONObject(rec.finalResult).optString("text")
    }

    @Test
    fun `speech on the right channel only is transcribed through the louder-channel stream`() {
        val text = transcribe(MonoPcmInputStream(DeadLeftMic(speech)))
        assertTrue(listOf("quick", "brown", "fox", "lazy", "dog").count { it in text } >= 4, "got: '$text'")
    }

    @Test
    fun `control - reading only the dead left channel, as mono capture did, loses the speech`() {
        val source = DeadLeftMic(speech)
        val leftOnly = java.io.ByteArrayOutputStream()
        val buf = ShortArray(3200)
        while (true) {
            val n = source.read(buf)
            if (n < 0) break
            for (f in 0 until n / 2) { val s = buf[2 * f].toInt(); leftOnly.write(s and 0xFF); leftOnly.write((s shr 8) and 0xFF) }
        }
        // Hiss decodes to at most a filler word (the phone showed "The."/"Huh."), never the spoken words.
        val text = transcribe(leftOnly.toByteArray().inputStream())
        assertEquals(0, listOf("quick", "brown", "fox", "lazy", "dog").count { it in text }, "got: '$text'")
    }
}
