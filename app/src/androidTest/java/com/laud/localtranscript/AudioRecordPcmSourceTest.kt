package com.laud.localtranscript

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs against the phone's real microphone. */
@RunWith(AndroidJUnit4::class)
class AudioRecordPcmSourceTest {

    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.RECORD_AUDIO)

    @Test
    fun deliversStereoFramesFromTheMic() {
        val source = AudioRecordPcmSource(16000)
        try {
            val buf = ShortArray(3200)
            var total = 0
            repeat(5) {
                val n = source.read(buf)
                assertTrue("read returned $n", n >= 0 && n <= buf.size)
                assertEquals("stereo reads come in L/R pairs", 0, n % 2)
                total += n
            }
            assertTrue("expected audio from the mic, got $total samples", total > 0)
        } finally {
            source.close()
        }
    }

    @Test
    fun readReturnsEndOfStreamAfterClose() {
        val source = AudioRecordPcmSource(16000)
        source.close()
        assertEquals(-1, source.read(ShortArray(320)))
        source.close() // closing twice is harmless
    }

    @Test
    fun recordsTwoDistinctChannelsAtTheRequestedRate() {
        val source = AudioRecordPcmSource(16000)
        try {
            assertEquals(2, source.channelCount)
            assertEquals(16000, source.sampleRate)
        } finally {
            source.close()
        }
    }
}
