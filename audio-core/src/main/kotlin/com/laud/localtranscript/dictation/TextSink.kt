package com.laud.localtranscript.dictation

/** The text field being dictated into: the few InputConnection calls dictation needs. */
interface TextSink {
    /** Shows [text] as provisional (underlined) words at the cursor, replacing earlier composing text. */
    fun setComposing(text: String)
    /** Replaces any composing text with [text] for good. */
    fun commit(text: String)
    /** Up to [n] characters before the cursor, composing text included; null if the field won't say. */
    fun textBeforeCursor(n: Int): String?
}
