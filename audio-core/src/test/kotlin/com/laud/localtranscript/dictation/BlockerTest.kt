package com.laud.localtranscript.dictation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class BlockerTest {
    @ParameterizedTest(name = "mic={0} model={1} -> {2}")
    @CsvSource(
        "true,  true,  None",
        "true,  false, Model",
        "false, true,  Microphone",
        // Without the mic nothing can work, so that is what the user is sent to fix first.
        "false, false, Microphone",
    )
    fun `what stops the keyboard from listening`(mic: Boolean, model: Boolean, expected: Blocker) {
        assertEquals(expected, Blocker.of(micGranted = mic, modelReady = model))
    }
}
