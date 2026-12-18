package com.laud.localtranscript.dictation

/**
 * A text field that behaves like Android's InputConnection for the calls dictation makes: composing text
 * sits at the cursor, is replaced by the next setComposing/commit, and counts as "before the cursor".
 */
class FakeEditor(initial: String = "") : TextSink {
    private val committed = StringBuilder(initial)
    var composing = ""
        private set

    /** What the user sees in the field. */
    val text: String get() = committed.toString() + composing

    override fun setComposing(text: String) { composing = text }
    override fun commit(text: String) { composing = ""; committed.append(text) }
    override fun textBeforeCursor(n: Int): String = text.takeLast(n)
}
