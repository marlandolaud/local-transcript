package com.laud.localtranscript.dictation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class DictationControllerTest {

    private fun listening(initial: String = ""): Triple<FakeEditor, DictationController, Int> {
        val editor = FakeEditor(initial)
        val controller = DictationController(editor)
        return Triple(editor, controller, controller.start())
    }

    // ---- stages ------------------------------------------------------------------------------------

    @Test
    fun `a new controller is idle`() {
        assertEquals(Stage.Idle, DictationController(FakeEditor()).stage)
    }

    @Test
    fun `start moves to listening`() {
        val (_, c, _) = listening()
        assertEquals(Stage.Listening, c.stage)
    }

    @Test
    fun `start while already listening keeps the same session`() {
        val (_, c, id) = listening()
        assertEquals(id, c.start())
        assertEquals(Stage.Listening, c.stage)
    }

    @Test
    fun `each take gets a fresh session id`() {
        val (_, c, first) = listening()
        c.abandon()
        assertNotEquals(first, c.start())
    }

    @Test
    fun `stop while listening moves to finishing`() {
        val (_, c, _) = listening()
        assertTrue(c.stop())
        assertEquals(Stage.Finishing, c.stage)
    }

    @Test
    fun `stop while idle does nothing`() {
        val c = DictationController(FakeEditor())
        assertFalse(c.stop())
        assertEquals(Stage.Idle, c.stage)
    }

    @Test
    fun `stop while finishing does nothing`() {
        val (_, c, _) = listening()
        c.stop()
        assertFalse(c.stop())
        assertEquals(Stage.Finishing, c.stage)
    }

    @Test
    fun `start while finishing is refused`() {
        val (_, c, id) = listening()
        c.stop()
        assertEquals(id, c.start())
        assertEquals(Stage.Finishing, c.stage)
    }

    // ---- live text ---------------------------------------------------------------------------------

    @Test
    fun `partial words are shown as composing text`() {
        val (e, c, id) = listening()
        c.onPartial(id, "hello wor")
        assertEquals("Hello wor", e.composing)
        assertEquals("Hello wor", e.text)
    }

    @Test
    fun `a newer partial replaces the older one`() {
        val (e, c, id) = listening()
        c.onPartial(id, "hello wor")
        c.onPartial(id, "hello world")
        assertEquals("Hello world", e.text)
    }

    @Test
    fun `a result commits the utterance`() {
        val (e, c, id) = listening()
        c.onPartial(id, "hello wor")
        c.onResult(id, "hello world")
        assertEquals("", e.composing)
        assertEquals("Hello world", e.text)
    }

    @Test
    fun `the next utterance is spaced from the last one and not capitalized`() {
        val (e, c, id) = listening()
        c.onResult(id, "hello world")
        c.onPartial(id, "how are")
        assertEquals("Hello world how are", e.text)
        c.onResult(id, "how are you")
        assertEquals("Hello world how are you", e.text)
    }

    @Test
    fun `an empty partial clears composing words that were retracted`() {
        val (e, c, id) = listening("Hi")
        c.onPartial(id, "the")
        c.onPartial(id, "")
        assertEquals("Hi", e.text)
    }

    @Test
    fun `an empty partial with nothing composing leaves the field alone`() {
        val (e, c, id) = listening("Hi")
        c.onPartial(id, "")
        assertEquals("Hi", e.text)
        assertEquals("", e.composing)
    }

    @Test
    fun `an empty result clears composing words`() {
        val (e, c, id) = listening("Hi")
        c.onPartial(id, "huh")
        c.onResult(id, "")
        assertEquals("Hi", e.text)
        assertEquals("", e.composing)
    }

    @Test
    fun `an empty result with nothing composing leaves the field alone`() {
        val (e, c, id) = listening("Hi")
        c.onResult(id, "  ")
        assertEquals("Hi", e.text)
    }

    @Test
    fun `surrounding whitespace from the recognizer is trimmed`() {
        val (e, c, id) = listening()
        c.onResult(id, "  hello  ")
        assertEquals("Hello", e.text)
    }

    // ---- spacing and capitalization against existing field text -------------------------------------

    @ParameterizedTest(name = "field ''{0}'' + ''hello'' -> ''{1}''")
    @CsvSource(
        "'',            'Hello'",
        "'Hi',          'Hi hello'",
        "'Hi ',         'Hi hello'",
        "'Done.',       'Done. Hello'",
        "'Done. ',      'Done. Hello'",
        "'Really?',     'Really? Hello'",
        "'Wow!',        'Wow! Hello'",
        "'e.g',         'e.g hello'",
        "'call me,',    'call me, hello'",
    )
    fun `dictation fits the text already before the cursor`(before: String, expected: String) {
        val (e, c, id) = listening(before)
        c.onResult(id, "hello")
        assertEquals(expected, e.text)
    }

    @Test
    fun `a new line counts as whitespace, so no extra space is added`() {
        val (e, c, id) = listening("Dear Sam,\n")
        c.onResult(id, "thanks")
        assertEquals("Dear Sam,\nthanks", e.text)
    }

    @Test
    fun `a field that reports nothing before the cursor is treated as empty`() {
        class Blind(private val editor: FakeEditor = FakeEditor()) : TextSink by editor {
            val text get() = editor.text
            override fun textBeforeCursor(n: Int): String? = null
        }
        val blind = Blind()
        val c = DictationController(blind)
        val id = c.start()
        c.onResult(id, "hello")
        assertEquals("Hello", blind.text)
    }

    @Test
    fun `the field is only read at the start of an utterance, not mid-composition`() {
        // While composing, Android counts the composing words as "before the cursor"; reading then would
        // see "hello" and wrongly decide the field ends in a word.
        val (e, c, id) = listening()
        c.onPartial(id, "hello")
        c.onPartial(id, "hello there")
        assertEquals("Hello there", e.text)
    }

    // ---- stale sessions ----------------------------------------------------------------------------

    @Test
    fun `reports from an abandoned take never reach the field`() {
        val (e, c, old) = listening("Hi")
        c.abandon()
        val now = c.start()
        c.onPartial(old, "ghost")
        c.onResult(old, "ghost")
        assertFalse(c.onFinal(old, "ghost"))
        assertEquals("Hi", e.text)
        assertEquals(Stage.Listening, c.stage)
        c.onResult(now, "real")
        assertEquals("Hi real", e.text)
    }

    @Test
    fun `reports while idle are ignored`() {
        val editor = FakeEditor()
        val c = DictationController(editor)
        val id = c.start()
        c.abandon()
        for (guess in listOf(0, id, id + 1)) {
            c.onPartial(guess, "x")
            c.onResult(guess, "x")
            assertFalse(c.onFinal(guess, "x"))
        }
        assertEquals("", editor.text)
    }

    // ---- ending a take -----------------------------------------------------------------------------

    @Test
    fun `the final result after stop commits the tail and asks to switch back`() {
        val (e, c, id) = listening()
        c.onPartial(id, "last wor")
        c.stop()
        assertTrue(c.onFinal(id, "last words"))
        assertEquals("Last words", e.text)
        assertEquals(Stage.Idle, c.stage)
    }

    @Test
    fun `a final result without stop (mic died) settles but stays in the panel`() {
        val (e, c, id) = listening()
        assertFalse(c.onFinal(id, "cut off"))
        assertEquals("Cut off", e.text)
        assertEquals(Stage.Idle, c.stage)
    }

    @Test
    fun `nothing from a settled take can arrive afterwards`() {
        val (e, c, id) = listening()
        c.stop()
        c.onFinal(id, "done")
        c.onResult(id, "late")
        assertEquals("Done", e.text)
    }

    @Test
    fun `abandon drops in-flight words and goes idle`() {
        val (e, c, id) = listening("Hi")
        c.onPartial(id, "half a sent")
        c.abandon()
        assertEquals("Hi", e.text)
        assertEquals("", e.composing)
        assertEquals(Stage.Idle, c.stage)
    }

    @Test
    fun `abandon keeps words that were already committed`() {
        val (e, c, id) = listening()
        c.onResult(id, "keep me")
        c.abandon()
        assertEquals("Keep me", e.text)
    }

    @Test
    fun `abandon while idle touches nothing`() {
        val editor = FakeEditor("Hi")
        val c = DictationController(editor)
        c.abandon()
        assertEquals("Hi", editor.text)
        assertEquals(Stage.Idle, c.stage)
    }

    @Test
    fun `fail settles the take, drops composing words and does not switch back`() {
        val (e, c, id) = listening("Hi")
        c.onPartial(id, "par")
        assertTrue(c.fail(id))
        assertEquals("Hi", e.text)
        assertEquals(Stage.Idle, c.stage)
        c.onResult(id, "late")
        assertEquals("Hi", e.text)
    }

    @Test
    fun `fail from a stale session is ignored`() {
        val (_, c, old) = listening()
        c.abandon()
        c.start()
        assertFalse(c.fail(old))
        assertEquals(Stage.Listening, c.stage)
    }
}
