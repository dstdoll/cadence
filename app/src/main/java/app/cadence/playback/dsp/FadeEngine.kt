package app.cadence.playback.dsp

import kotlin.math.PI
import kotlin.math.cos

/**
 * Smooth raised-cosine track-edge fade-in and fade-out envelope applied per frame in [DspAudioSink].
 */
class FadeEngine(
    val sampleRate: Int,
    fadeInSec: Double,
    fadeOutSec: Double,
) {
    private val fadeInMs = fadeInSec.coerceIn(0.0, 10.0) * 1000.0
    private val fadeOutMs = fadeOutSec.coerceIn(0.0, 10.0) * 1000.0
    val active: Boolean = fadeInMs > 0.0 || fadeOutMs > 0.0

    fun processFrame(frame: DoubleArray, channels: Int, positionMs: Double, durationMs: Double?) {
        if (!active) return
        var gain = 1.0
        if (fadeInMs > 0.0 && positionMs < fadeInMs) {
            val t = (positionMs / fadeInMs).coerceIn(0.0, 1.0)
            gain *= 0.5 * (1.0 - cos(PI * t))
        }
        if (fadeOutMs > 0.0 && durationMs != null && durationMs > fadeOutMs) {
            val remainingMs = (durationMs - positionMs).coerceAtLeast(0.0)
            if (remainingMs < fadeOutMs) {
                val t = (remainingMs / fadeOutMs).coerceIn(0.0, 1.0)
                gain *= 0.5 * (1.0 - cos(PI * t))
            }
        }
        if (gain < 1.0) {
            for (c in 0 until channels) frame[c] *= gain
        }
    }
}
