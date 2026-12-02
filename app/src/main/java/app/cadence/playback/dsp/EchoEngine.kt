package app.cadence.playback.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stereo / ping-pong delay line with a warm one-pole low-pass filter in the feedback loop.
 *
 * Feedback is capped at [MAX_FEEDBACK] for unconditional stability. Not thread-safe — owned by
 * the audio-thread [DspAudioSink].
 */
class EchoEngine(
    val sampleRate: Int,
    val channels: Int,
    delayMs: Double,
    feedback: Double,
    mix: Double,
    private val pingPong: Boolean,
) {
    constructor(
        sampleRate: Int,
        channels: Int,
        delayMs: Int,
        feedback: Double,
        mix: Double,
        pingPong: Boolean,
    ) : this(sampleRate, channels, delayMs.toDouble(), feedback, mix, pingPong)

    private val wetMix = mix.coerceIn(0.0, 1.0)
    private val fb = feedback.coerceIn(0.0, MAX_FEEDBACK)
    private val clampedDelayMs = delayMs.coerceIn(MIN_DELAY_MS.toDouble(), MAX_DELAY_MS.toDouble())
    private val delaySamples = max(1, (sampleRate.coerceAtLeast(1) * clampedDelayMs / 1000.0).roundToInt())
    private val processChannels = channels.coerceAtMost(2).coerceAtLeast(1)

    val active: Boolean = wetMix > 0.0

    private val bufferSize = max(delaySamples + 1, (sampleRate.coerceAtLeast(1) * MAX_DELAY_MS / 1000.0).roundToInt() + 1)
    private val buffers = Array(processChannels) { DoubleArray(bufferSize) }
    private val lpState = DoubleArray(processChannels)
    private var writeIndex = 0

    fun reset() {
        for (b in buffers) b.fill(0.0)
        lpState.fill(0.0)
        writeIndex = 0
    }

    /** Preserves delay-line memory from [old] when format matches so live tweaks do not cut off repeats. */
    fun copyStateFrom(old: EchoEngine?) {
        if (old == null || old.sampleRate != sampleRate || old.processChannels != processChannels) return
        val copyLen = min(buffers[0].size, old.buffers[0].size)
        for (ch in 0 until processChannels) {
            System.arraycopy(old.buffers[ch], 0, buffers[ch], 0, copyLen)
            lpState[ch] = old.lpState[ch]
        }
        writeIndex = old.writeIndex % buffers[0].size
    }

    fun processFrame(frame: DoubleArray, frameChannels: Int) {
        if (!active) return
        val readIndex = (writeIndex - delaySamples + bufferSize) % bufferSize
        if (processChannels == 1 || frameChannels == 1) {
            val dry = frame[0]
            val delayed = buffers[0][readIndex]
            val filtered = filterFeedback(0, delayed)
            buffers[0][writeIndex] = dry + filtered * fb
            frame[0] = dry * (1.0 - wetMix * 0.5) + delayed * wetMix
        } else {
            val dryL = frame[0]
            val dryR = frame[1]
            val delayedL = buffers[0][readIndex]
            val delayedR = buffers[1][readIndex]
            val filtL = filterFeedback(0, delayedL)
            val filtR = filterFeedback(1, delayedR)
            if (pingPong) {
                // First tap bounces to the opposite channel, then alternates L <-> R on each repeat.
                buffers[0][writeIndex] = dryR + filtR * fb
                buffers[1][writeIndex] = dryL + filtL * fb
            } else {
                buffers[0][writeIndex] = dryL + filtL * fb
                buffers[1][writeIndex] = dryR + filtR * fb
            }
            val dryGain = 1.0 - wetMix * 0.5
            frame[0] = dryL * dryGain + delayedL * wetMix
            frame[1] = dryR * dryGain + delayedR * wetMix
        }
        if (++writeIndex >= bufferSize) writeIndex = 0
    }

    private fun filterFeedback(ch: Int, sample: Double): Double {
        val clean = if (abs(sample) < DENORMAL_FLOOR) 0.0 else sample
        val next = lpState[ch] + FEEDBACK_LP_COEFF * (clean - lpState[ch])
        lpState[ch] = if (abs(next) < DENORMAL_FLOOR) 0.0 else next
        return lpState[ch]
    }

    companion object {
        const val MIN_DELAY_MS = 50
        const val MAX_DELAY_MS = 800
        const val MAX_FEEDBACK = 0.85
        private const val FEEDBACK_LP_COEFF = 0.65
        private const val DENORMAL_FLOOR = 1e-18
    }
}
