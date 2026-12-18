package com.laud.localtranscript.dictation

/** What, if anything, stops the keyboard from listening right now. */
enum class Blocker {
    None, Microphone, Model;

    companion object {
        // Without the mic nothing can work, so that is the one the user is sent to fix first.
        fun of(micGranted: Boolean, modelReady: Boolean): Blocker = when {
            !micGranted -> Microphone
            !modelReady -> Model
            else -> None
        }
    }
}
