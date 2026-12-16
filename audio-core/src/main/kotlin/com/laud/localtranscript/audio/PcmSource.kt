package com.laud.localtranscript.audio

/** A live source of interleaved 16-bit stereo PCM, such as a microphone. */
interface PcmSource {
    /** Fills [buffer] and returns how many samples were written, 0 if none yet, or -1 once the source has ended. */
    fun read(buffer: ShortArray): Int

    /** Stops the source; further reads return -1. */
    fun close()
}
