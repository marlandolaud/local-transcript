package com.laud.localtranscript.audio

/**
 * Turns interleaved stereo PCM (L,R,L,R…) into mono by passing through whichever channel is louder.
 *
 * Some phones fill mono capture from a single mic, and if that mic is blocked or faulty the app hears
 * silence while other apps (recording stereo) work. Capturing stereo and following the louder channel
 * sidesteps that. Loudness is smoothed across buffers so the choice doesn't flip mid-word.
 *
 * @param smoothing weight of past loudness, in [0, 1). 0 = decide on each buffer alone.
 */
class LouderChannelDownmixer(private val smoothing: Double = 0.9) {

    init {
        require(smoothing >= 0.0 && smoothing < 1.0) { "smoothing must be in [0, 1), was $smoothing" }
    }

    private var leftEnergy = 0.0
    private var rightEnergy = 0.0

    /** Downmixes the first [count] samples of [interleaved]; [count] must be even. */
    fun downmix(interleaved: ShortArray, count: Int): ShortArray {
        require(count >= 0 && count <= interleaved.size) { "count $count outside 0..${interleaved.size}" }
        require(count % 2 == 0) { "stereo sample count must be even, was $count" }
        val frames = count / 2
        if (frames == 0) return ShortArray(0)

        var leftSum = 0.0
        var rightSum = 0.0
        for (f in 0 until frames) {
            val l = interleaved[2 * f].toDouble()
            val r = interleaved[2 * f + 1].toDouble()
            leftSum += l * l
            rightSum += r * r
        }
        leftEnergy = smoothing * leftEnergy + (1 - smoothing) * (leftSum / frames)
        rightEnergy = smoothing * rightEnergy + (1 - smoothing) * (rightSum / frames)

        val channel = if (rightEnergy > leftEnergy) 1 else 0
        return ShortArray(frames) { f -> interleaved[2 * f + channel] }
    }
}
