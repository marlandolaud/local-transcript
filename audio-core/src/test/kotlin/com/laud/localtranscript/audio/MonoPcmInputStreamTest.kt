package com.laud.localtranscript.audio

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MonoPcmInputStreamTest {

    /** Hands out pre-made interleaved stereo chunks, then reports end of stream. */
    private class FakeSource(vararg chunks: ShortArray) : PcmSource {
        private val queue = ArrayDeque(chunks.toList())
        var closed = false
        var lastBufferSize = -1
        override fun read(buffer: ShortArray): Int {
            lastBufferSize = buffer.size
            if (closed) return -1
            val next = queue.removeFirstOrNull() ?: return -1
            next.copyInto(buffer)
            return next.size
        }
        override fun close() { closed = true }
    }

    private fun le(vararg samples: Int): ByteArray =
        samples.flatMap { listOf((it and 0xFF).toByte(), ((it shr 8) and 0xFF).toByte()) }.toByteArray()

    private fun readAll(stream: MonoPcmInputStream, chunk: Int = 4096): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(chunk)
        while (true) {
            val n = stream.read(buf, 0, buf.size)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @Test
    fun `serves the louder channel as 16-bit little-endian mono`() {
        // L silent, R = 258 (0x0102), -2 (0xFFFE)
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, 258, 0, -2)))
        assertArrayEquals(le(258, -2), readAll(stream))
    }

    @Test
    fun `returns -1 once the source has ended`() {
        val stream = MonoPcmInputStream(FakeSource())
        assertEquals(-1, stream.read(ByteArray(10), 0, 10))
    }

    @Test
    fun `keeps leftover bytes when the caller asks for fewer than one chunk`() {
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, 1, 0, 2, 0, 3)))
        val all = readAll(stream, chunk = 3)
        assertArrayEquals(le(1, 2, 3), all)
    }

    @Test
    fun `writes into the requested offset of the caller's buffer`() {
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, 5)))
        val buf = ByteArray(6) { 9 }
        val n = stream.read(buf, 3, 2)
        assertEquals(2, n)
        assertArrayEquals(byteArrayOf(9, 9, 9, 5, 0, 9), buf)
    }

    @Test
    fun `a zero-length read returns zero without touching the source`() {
        val source = FakeSource(shortArrayOf(0, 1))
        val stream = MonoPcmInputStream(source)
        assertEquals(0, stream.read(ByteArray(4), 0, 0))
        assertArrayEquals(le(1), readAll(stream))
    }

    @Test
    fun `single-byte reads return unsigned bytes then -1`() {
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, -1)))
        assertEquals(listOf(0xFF, 0xFF, -1), listOf(stream.read(), stream.read(), stream.read()))
    }

    @Test
    fun `skips empty reads from the source until audio arrives`() {
        val stream = MonoPcmInputStream(FakeSource(ShortArray(0), ShortArray(0), shortArrayOf(0, 7)))
        assertArrayEquals(le(7), readAll(stream))
    }

    @Test
    fun `close closes the source and later reads report end of stream`() {
        val source = FakeSource(shortArrayOf(0, 1))
        val stream = MonoPcmInputStream(source)
        stream.close()
        assertTrue(source.closed)
        assertEquals(-1, stream.read(ByteArray(4), 0, 4))
    }

    @Test
    fun `reads from the source in chunks of the configured stereo size`() {
        val source = FakeSource(shortArrayOf(0, 1))
        MonoPcmInputStream(source, stereoSamplesPerRead = 640).read(ByteArray(2), 0, 2)
        assertEquals(640, source.lastBufferSize)
    }

    @Test
    fun `rejects an odd or non-positive chunk size`() {
        assertThrows<IllegalArgumentException> { MonoPcmInputStream(FakeSource(), stereoSamplesPerRead = 3) }
        assertThrows<IllegalArgumentException> { MonoPcmInputStream(FakeSource(), stereoSamplesPerRead = 0) }
    }

    @Test
    fun `rejects offsets and lengths outside the caller's buffer`() {
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, 1)))
        assertThrows<IndexOutOfBoundsException> { stream.read(ByteArray(4), 3, 2) }
        assertThrows<IndexOutOfBoundsException> { stream.read(ByteArray(4), -1, 1) }
        assertThrows<IndexOutOfBoundsException> { stream.read(ByteArray(4), 0, -1) }
        // Fits from 0 but not from offset 1: must be rejected up front, not partially served.
        assertThrows<IndexOutOfBoundsException> { stream.read(ByteArray(4), 1, 4) }
    }

    @Test
    fun `a large read after a partial one returns only the bytes left in the chunk`() {
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(0, 0x0201), shortArrayOf(0, 0x0403)))
        assertEquals(0x01, stream.read())
        val buf = ByteArray(10)
        assertEquals(1, stream.read(buf, 0, 10))
        assertEquals(0x02.toByte(), buf[0])
        assertEquals(2, stream.read(buf, 0, 10))
    }

    @Test
    fun `uses the given downmixer so channel choice carries across reads`() {
        val mixer = LouderChannelDownmixer(smoothing = 0.0)
        val stream = MonoPcmInputStream(FakeSource(shortArrayOf(4, 0), shortArrayOf(0, 6)), mixer, stereoSamplesPerRead = 2)
        assertArrayEquals(le(4, 6), readAll(stream))
    }
}
