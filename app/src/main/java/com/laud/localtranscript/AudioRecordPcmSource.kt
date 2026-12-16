package com.laud.localtranscript

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.laud.localtranscript.audio.PcmSource
import java.io.IOException

/**
 * The phone's microphone as interleaved 16-bit stereo. Recording stereo (rather than mono) gets audio from
 * two mics, so a blocked or faulty one doesn't silence the app; [com.laud.localtranscript.audio.LouderChannelDownmixer]
 * then keeps the good one. Starts recording on construction; the caller must hold RECORD_AUDIO.
 */
@SuppressLint("MissingPermission")
class AudioRecordPcmSource(val sampleRate: Int) : PcmSource {

    val channelCount: Int get() = recorder.channelCount

    private val recorder: AudioRecord
    private val lock = Any()
    @Volatile private var closed = false

    init {
        val minBytes = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate,
            AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, sampleRate * 2 /* 0.5 s of stereo 16-bit */),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("Failed to initialize recorder. Microphone might be already in use.")
        }
        recorder.startRecording()
    }

    override fun read(buffer: ShortArray): Int = synchronized(lock) {
        if (closed) return -1
        // Read whole L/R frames only so channels never swap places.
        val n = recorder.read(buffer, 0, buffer.size - buffer.size % 2)
        when {
            closed -> -1
            n < 0 -> throw IOException("Microphone read failed ($n)")
            else -> n - n % 2
        }
    }

    /** Safe from any thread: stop() unblocks a pending read, then release waits for that read to return. */
    override fun close() {
        if (closed) return
        closed = true
        recorder.stop()
        synchronized(lock) { recorder.release() }
    }
}
