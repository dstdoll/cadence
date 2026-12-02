package app.cadence.playback.dsp

enum class FilterMode { LowPass, HighPass, BandPass }

/**
 * Resonant per-channel biquad filter (Low-Pass, High-Pass, or Band-Pass) in double precision.
 * Cutoff is clamped safely below Nyquist to keep the biquad unconditionally stable.
 */
class FilterEngine(
    val sampleRate: Int,
    val channels: Int,
    val mode: FilterMode,
    cutoffHz: Double,
    q: Double,
) {
    private val safeCutoff = cutoffHz.coerceIn(20.0, sampleRate * 0.45)
    private val safeQ = q.coerceIn(0.3, 10.0)
    private val filters: Array<Biquad> = Array(channels) {
        when (mode) {
            FilterMode.LowPass -> Biquad.lowPass(sampleRate, safeCutoff, safeQ)
            FilterMode.HighPass -> Biquad.highPass(sampleRate, safeCutoff, safeQ)
            FilterMode.BandPass -> Biquad.bandPass(sampleRate, safeCutoff, safeQ)
        }
    }

    fun reset() {
        filters.forEach { it.reset() }
    }

    fun copyStateFrom(old: FilterEngine?) {
        if (old == null || old.channels != channels || old.mode != mode) return
        for (c in filters.indices) filters[c].copyStateFrom(old.filters[c])
    }

    fun processFrame(frame: DoubleArray, frameChannels: Int) {
        val count = minOf(frameChannels, filters.size)
        for (c in 0 until count) {
            frame[c] = filters[c].process(frame[c])
        }
    }
}
