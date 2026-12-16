package com.laud.localtranscript.audio

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class LouderChannelDownmixerTest {

    /** Interleaves two equal-length channels into L,R,L,R… */
    private fun stereo(left: ShortArray, right: ShortArray): ShortArray =
        ShortArray(left.size * 2) { i -> if (i % 2 == 0) left[i / 2] else right[i / 2] }

    private fun tone(n: Int, amp: Int) = ShortArray(n) { i -> (if (i % 2 == 0) amp else -amp).toShort() }
    private fun silence(n: Int) = ShortArray(n)

    @Test
    fun `outputs the right channel when only the right channel has sound`() {
        val right = shortArrayOf(1000, -2000, 3000, -4000)
        val out = LouderChannelDownmixer().downmix(stereo(silence(4), right), 8)
        assertArrayEquals(right, out)
    }

    @Test
    fun `outputs the left channel when only the left channel has sound`() {
        val left = shortArrayOf(500, -600, 700, -800)
        val out = LouderChannelDownmixer().downmix(stereo(left, silence(4)), 8)
        assertArrayEquals(left, out)
    }

    @Test
    fun `picks the louder channel when both have sound`() {
        val left = tone(4, 100)
        val right = tone(4, 3000)
        assertArrayEquals(right, LouderChannelDownmixer().downmix(stereo(left, right), 8))
    }

    @Test
    fun `defaults to the left channel when both are silent`() {
        val left = shortArrayOf(0, 1, 0, -1)
        val out = LouderChannelDownmixer().downmix(stereo(left, silence(4)).also { it.fill(0) }, 8)
        assertArrayEquals(silence(4), out)
        // Equal energy: still left, so a mono-capable device with identical channels behaves as before.
        val equal = stereo(tone(4, 50), tone(4, 50).map { (-it).toShort() }.toShortArray())
        assertArrayEquals(tone(4, 50), LouderChannelDownmixer().downmix(equal, 8))
    }

    @Test
    fun `only reads the first count samples of the buffer`() {
        val buf = stereo(shortArrayOf(0, 0, 9, 9), shortArrayOf(10, 20, 9, 9))
        assertArrayEquals(shortArrayOf(10, 20), LouderChannelDownmixer().downmix(buf, 4))
    }

    @Test
    fun `returns an empty array for zero samples`() {
        assertEquals(0, LouderChannelDownmixer().downmix(ShortArray(8), 0).size)
    }

    @Test
    fun `rejects an odd sample count because stereo frames come in pairs`() {
        assertThrows<IllegalArgumentException> { LouderChannelDownmixer().downmix(ShortArray(8), 3) }
    }

    @Test
    fun `rejects a count larger than the buffer or negative`() {
        assertThrows<IllegalArgumentException> { LouderChannelDownmixer().downmix(ShortArray(4), 6) }
        assertThrows<IllegalArgumentException> { LouderChannelDownmixer().downmix(ShortArray(4), -2) }
    }

    @Test
    fun `a single loud buffer on the other channel does not flip the choice mid-speech`() {
        val mixer = LouderChannelDownmixer()
        repeat(30) { mixer.downmix(stereo(silence(160), tone(160, 2000)), 320) }
        val blipLeft = tone(160, 2000)
        val out = mixer.downmix(stereo(blipLeft, silence(160)), 320)
        assertArrayEquals(silence(160), out, "should still follow the right channel")
    }

    @Test
    fun `switches to the other channel once it stays louder`() {
        val mixer = LouderChannelDownmixer()
        repeat(30) { mixer.downmix(stereo(silence(160), tone(160, 2000)), 320) }
        val left = tone(160, 2000)
        var out = ShortArray(0)
        repeat(20) { out = mixer.downmix(stereo(left, silence(160)), 320) }
        assertArrayEquals(left, out)
    }

    @Test
    fun `switches after the expected number of buffers, not immediately and not never`() {
        // With smoothing 0.9 the new channel's smoothed energy overtakes the old one on the 7th buffer.
        val mixer = LouderChannelDownmixer(smoothing = 0.9)
        repeat(60) { mixer.downmix(stereo(silence(2), tone(2, 1000)), 4) }
        val picks = (1..8).map { mixer.downmix(stereo(tone(2, 1000), silence(2)), 4)[0] != 0.toShort() }
        assertEquals(listOf(false, false, false, false, false, false, true, true), picks)
    }

    @Test
    fun `rejects smoothing outside zero to one`() {
        assertThrows<IllegalArgumentException> { LouderChannelDownmixer(smoothing = 1.0) }
        assertThrows<IllegalArgumentException> { LouderChannelDownmixer(smoothing = -0.1) }
    }

    @Test
    fun `smoothing of zero reacts to each buffer on its own`() {
        val mixer = LouderChannelDownmixer(smoothing = 0.0)
        mixer.downmix(stereo(silence(2), tone(2, 1000)), 4)
        assertArrayEquals(tone(2, 5), mixer.downmix(stereo(tone(2, 5), silence(2)), 4))
    }
}
