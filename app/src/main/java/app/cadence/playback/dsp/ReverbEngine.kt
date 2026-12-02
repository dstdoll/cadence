package app.cadence.playback.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Freeverb-inspired stereo algorithmic reverb in double precision.
 *
 * Uses 8 parallel low-pass-feedback comb filters followed by 4 series all-pass filters per
 * channel, with delay lengths scaled by `sampleRate / 44_100.0` and a stereo spread offset on the
 * right channel. Not thread-safe — owned by the audio-thread [DspAudioSink].
 */
class ReverbEngine(
    val sampleRate: Int,
    val channels: Int,
    mix: Double,
    roomSize: Double,
    damping: Double,
    preDelayMs: Double = 0.0,
) {
    private val wetMix = mix.coerceIn(0.0, 1.0)
    private val feedback = ROOM_OFFSET + roomSize.coerceIn(0.0, 1.0) * ROOM_SCALE
    private val damp1 = damping.coerceIn(0.0, 1.0) * DAMP_SCALE
    private val damp2 = 1.0 - damp1
    private val preDelaySamples = (sampleRate.coerceAtLeast(1) * preDelayMs.coerceIn(0.0, MAX_PRE_DELAY_MS) / 1000.0).roundToInt()

    val active: Boolean = wetMix > 0.0

    private val processChannels = channels.coerceAtMost(2).coerceAtLeast(1)
    private val preDelayBufferSize = max(1, (sampleRate.coerceAtLeast(1) * MAX_PRE_DELAY_MS / 1000.0).roundToInt() + 1)
    private val preDelayBuffer = DoubleArray(preDelayBufferSize)
    private var preDelayIndex = 0
    private val combs: Array<Array<CombFilter>>
    private val allpasses: Array<Array<AllpassFilter>>

    init {
        val scale = sampleRate.coerceAtLeast(1) / 44_100.0
        combs = Array(processChannels) { ch ->
            val spread = if (ch == 1) STEREO_SPREAD else 0
            Array(COMB_TUNINGS.size) { i ->
                CombFilter(max(1, ((COMB_TUNINGS[i] + spread) * scale).roundToInt()))
            }
        }
        allpasses = Array(processChannels) { ch ->
            val spread = if (ch == 1) STEREO_SPREAD else 0
            Array(ALLPASS_TUNINGS.size) { i ->
                AllpassFilter(max(1, ((ALLPASS_TUNINGS[i] + spread) * scale).roundToInt()))
            }
        }
    }

    fun reset() {
        preDelayBuffer.fill(0.0)
        preDelayIndex = 0
        for (ch in combs) for (c in ch) c.reset()
        for (ch in allpasses) for (a in ch) a.reset()
    }

    /** Preserves delay-line memory from [old] when format matches so slider drags do not cut off the tail. */
    fun copyStateFrom(old: ReverbEngine?) {
        if (old == null || old.sampleRate != sampleRate || old.processChannels != processChannels) return
        if (old.preDelayBuffer.size == preDelayBuffer.size) {
            System.arraycopy(old.preDelayBuffer, 0, preDelayBuffer, 0, preDelayBuffer.size)
            preDelayIndex = old.preDelayIndex
        }
        for (ch in 0 until processChannels) {
            for (i in combs[ch].indices) combs[ch][i].copyFrom(old.combs[ch][i])
            for (i in allpasses[ch].indices) allpasses[ch][i].copyFrom(old.allpasses[ch][i])
        }
    }

    fun processFrame(frame: DoubleArray, frameChannels: Int) {
        if (!active) return
        val dryGain = 1.0 - wetMix * 0.5
        if (processChannels == 1 || frameChannels == 1) {
            val x = frame[0]
            val delayedInput = applyPreDelay(x * FIXED_GAIN)
            val wet = processChannel(0, delayedInput)
            frame[0] = x * dryGain + wet * wetMix
            return
        }
        val dryL = frame[0]
        val dryR = frame[1]
        val delayedInput = applyPreDelay((dryL + dryR) * 0.5 * FIXED_GAIN)
        val wetL = processChannel(0, delayedInput)
        val wetR = processChannel(1, delayedInput)
        frame[0] = dryL * dryGain + wetL * wetMix
        frame[1] = dryR * dryGain + wetR * wetMix
    }

    private fun applyPreDelay(sample: Double): Double {
        if (preDelaySamples <= 0) return sample
        val readIdx = (preDelayIndex - preDelaySamples + preDelayBufferSize) % preDelayBufferSize
        val out = preDelayBuffer[readIdx]
        preDelayBuffer[preDelayIndex] = sample
        if (++preDelayIndex >= preDelayBufferSize) preDelayIndex = 0
        return out
    }

    private fun processChannel(ch: Int, input: Double): Double {
        var out = 0.0
        val chCombs = combs[ch]
        for (i in chCombs.indices) {
            out += chCombs[i].process(input, feedback, damp1, damp2)
        }
        val chAllpass = allpasses[ch]
        for (i in chAllpass.indices) {
            out = chAllpass[i].process(out)
        }
        return out
    }

    private class CombFilter(size: Int) {
        private var buffer = DoubleArray(size)
        private var index = 0
        private var filterStore = 0.0

        fun reset() {
            buffer.fill(0.0)
            index = 0
            filterStore = 0.0
        }

        fun copyFrom(other: CombFilter) {
            if (other.buffer.size == buffer.size) {
                System.arraycopy(other.buffer, 0, buffer, 0, buffer.size)
                index = other.index
                filterStore = other.filterStore
            }
        }

        fun process(input: Double, feedback: Double, damp1: Double, damp2: Double): Double {
            val output = buffer[index]
            val cleanOut = if (abs(output) < DENORMAL_FLOOR) 0.0 else output
            filterStore = cleanOut * damp2 + filterStore * damp1
            if (abs(filterStore) < DENORMAL_FLOOR) filterStore = 0.0
            buffer[index] = input + filterStore * feedback
            if (++index >= buffer.size) index = 0
            return cleanOut
        }
    }

    private class AllpassFilter(size: Int) {
        private var buffer = DoubleArray(size)
        private var index = 0

        fun reset() {
            buffer.fill(0.0)
            index = 0
        }

        fun copyFrom(other: AllpassFilter) {
            if (other.buffer.size == buffer.size) {
                System.arraycopy(other.buffer, 0, buffer, 0, buffer.size)
                index = other.index
            }
        }

        fun process(input: Double): Double {
            val bufOut = buffer[index]
            val cleanBuf = if (abs(bufOut) < DENORMAL_FLOOR) 0.0 else bufOut
            val output = -input + cleanBuf
            buffer[index] = input + cleanBuf * ALLPASS_FEEDBACK
            if (++index >= buffer.size) index = 0
            return output
        }
    }

    private companion object {
        const val FIXED_GAIN = 0.015
        const val MAX_PRE_DELAY_MS = 150.0
        const val ROOM_SCALE = 0.28
        const val ROOM_OFFSET = 0.70
        const val DAMP_SCALE = 0.40
        const val ALLPASS_FEEDBACK = 0.5
        const val STEREO_SPREAD = 23
        const val DENORMAL_FLOOR = 1e-18
        val COMB_TUNINGS = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val ALLPASS_TUNINGS = intArrayOf(556, 441, 341, 225)
    }
}
