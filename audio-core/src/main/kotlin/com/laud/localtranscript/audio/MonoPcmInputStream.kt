package com.laud.localtranscript.audio

import java.io.InputStream

/**
 * Reads stereo PCM from [source], keeps the louder channel, and serves it as 16-bit little-endian mono bytes,
 * the format Vosk's recognizer expects. Ends (returns -1) when the source ends or after [close].
 */
class MonoPcmInputStream(
    private val source: PcmSource,
    private val downmixer: LouderChannelDownmixer = LouderChannelDownmixer(),
    stereoSamplesPerRead: Int = 3200,
) : InputStream() {

    init {
        require(stereoSamplesPerRead > 0 && stereoSamplesPerRead % 2 == 0) {
            "stereoSamplesPerRead must be a positive even number, was $stereoSamplesPerRead"
        }
    }

    private val stereo = ShortArray(stereoSamplesPerRead)
    private var pending = ByteArray(0)
    private var pendingPos = 0
    @Volatile private var closed = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
        if (len == 0) return 0
        if (pendingPos == pending.size && !fill()) return -1
        val n = minOf(len, pending.size - pendingPos)
        pending.copyInto(b, off, pendingPos, pendingPos + n)
        pendingPos += n
        return n
    }

    /** Pulls the next non-empty chunk from the source into [pending]; false at end of stream. */
    private fun fill(): Boolean {
        while (!closed) {
            val count = source.read(stereo)
            if (count < 0) return false
            if (count == 0) continue
            val mono = downmixer.downmix(stereo, count)
            pending = ByteArray(mono.size * 2)
            for (i in mono.indices) {
                val s = mono[i].toInt()
                pending[2 * i] = (s and 0xFF).toByte()
                pending[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
            }
            pendingPos = 0
            return true
        }
        return false
    }

    override fun close() {
        closed = true
        source.close()
    }
}
