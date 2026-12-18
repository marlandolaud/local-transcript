package com.laud.localtranscript.dictation

enum class Stage { Idle, Listening, Finishing }

/**
 * Turns recognizer reports into edits of the field being typed in, for one take at a time.
 *
 * In-flight words are shown as composing text and committed when the recognizer settles an utterance.
 * Every take has a session id; reports carrying an older id (a take that was abandoned or already
 * settled) are dropped, so they can never reach the field.
 */
class DictationController(private val sink: TextSink) {

    var stage = Stage.Idle
        private set
    private var session = 0

    // Spacing/capitalization for the utterance being composed, decided once at its first word:
    // after that the composing words themselves sit before the cursor and would mislead the check.
    private var lead: Lead? = null

    private class Lead(val space: Boolean, val capital: Boolean)

    /** Begins a take, or returns the current one if a take is already running. */
    fun start(): Int {
        if (stage == Stage.Idle) {
            session++
            stage = Stage.Listening
        }
        return session
    }

    /** The user pressed stop: the recognizer still owes the tail. */
    fun stop(): Boolean {
        if (stage != Stage.Listening) return false
        stage = Stage.Finishing
        return true
    }

    /** Drops the take: in-flight words vanish, committed ones stay. */
    fun abandon() {
        if (stage == Stage.Idle) return
        settle()
    }

    /** The take failed (recognizer error); same as abandoning it, for that take only. True if it was live. */
    fun fail(session: Int): Boolean {
        if (!live(session)) return false
        settle()
        return true
    }

    fun onPartial(session: Int, text: String) {
        if (!live(session)) return
        val words = text.trim()
        if (words.isEmpty()) {
            if (lead != null) { sink.setComposing(""); lead = null }
            return
        }
        sink.setComposing(fit(words))
    }

    fun onResult(session: Int, text: String) {
        if (live(session)) commit(text)
    }

    /** The take's last report. Returns true when the user stopped it and it is now complete. */
    fun onFinal(session: Int, text: String): Boolean {
        if (!live(session)) return false
        commit(text)
        val stopped = stage == Stage.Finishing
        settle()
        return stopped
    }

    private fun live(id: Int) = stage != Stage.Idle && id == session

    private fun commit(text: String) {
        val words = text.trim()
        if (words.isEmpty()) {
            if (lead != null) sink.commit("")
        } else {
            sink.commit(fit(words))
        }
        lead = null
    }

    // Words still composing belong to an unfinished utterance; a settled take drops them.
    private fun settle() {
        if (lead != null) sink.commit("")
        lead = null
        stage = Stage.Idle
        session++
    }

    private fun fit(words: String): String {
        val l = lead ?: decide().also { lead = it }
        val first = if (l.capital) words[0].uppercaseChar() + words.substring(1) else words
        return if (l.space) " $first" else first
    }

    private fun decide(): Lead {
        val before = sink.textBeforeCursor(LOOKBEHIND).orEmpty()
        if (before.isEmpty()) return Lead(space = false, capital = true)
        val space = !before.last().isWhitespace()
        val capital = SENTENCE_ENDS.contains(before.trimEnd().lastOrNull() ?: ' ')
        return Lead(space, capital)
    }

    private companion object {
        const val LOOKBEHIND = 8
        const val SENTENCE_ENDS = ".!?"
    }
}
