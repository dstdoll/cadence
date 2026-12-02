package app.cadence.state.settings

import kotlin.math.ln

/**
 * Built-in high-quality Playback EQ presets combining **both** parametric shelf/contour filters
 * and a log-frequency-interpolated graphic EQ curve that adapts cleanly to 8, 12, 16, or 24 bands.
 */
data class PlaybackEqPreset(
    val id: String,
    val name: String,
    val preampDb: Float,
    val parametric: List<EqBandSetting>,
    val graphicAnchors: List<Pair<Int, Float>>,
)

object PlaybackEqPresets {
    val all: List<PlaybackEqPreset> = listOf(
        PlaybackEqPreset(
            id = "flat",
            name = "Flat",
            preampDb = 0f,
            parametric = EqConfig.defaultParametricBands,
            graphicAnchors = listOf(20 to 0f, 1000 to 0f, 16000 to 0f),
        ),
        PlaybackEqPreset(
            id = "bass",
            name = "Bass",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(85, 3.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(250, -0.5f, 1.2f, EqFilterType.Peaking),
                EqBandSetting(10000, 0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 4.5f, 60 to 4f, 160 to 2f, 400 to 0f, 1000 to 0f, 16000 to 0f),
        ),
        PlaybackEqPreset(
            id = "bass_plus",
            name = "Bass+",
            preampDb = -1.5f,
            parametric = listOf(
                EqBandSetting(90, 5.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(260, -1.0f, 1.3f, EqFilterType.Peaking),
                EqBandSetting(10000, 0.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 6.5f, 60 to 6f, 140 to 3.5f, 400 to 0f, 1000 to 0f, 16000 to 0.5f),
        ),
        PlaybackEqPreset(
            id = "punchy_bass",
            name = "Punchy Bass",
            preampDb = -1.0f,
            parametric = listOf(
                EqBandSetting(65, 2.5f, 0.8f, EqFilterType.LowShelf),
                EqBandSetting(110, 3.5f, 1.6f, EqFilterType.Peaking),
                EqBandSetting(320, -1.5f, 1.4f, EqFilterType.Peaking),
            ),
            graphicAnchors = listOf(30 to 3f, 60 to 4.5f, 110 to 5f, 250 to 1f, 500 to -1f, 2000 to 0.5f, 16000 to 1f),
        ),
        PlaybackEqPreset(
            id = "soft_bass",
            name = "Soft Bass",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(85, -3.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1000, 0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(10000, 0.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to -5f, 60 to -4f, 160 to -2f, 400 to 0f, 1000 to 0.5f, 16000 to 0.5f),
        ),
        PlaybackEqPreset(
            id = "bass_treble",
            name = "Bass + Treble",
            preampDb = -1.0f,
            parametric = listOf(
                EqBandSetting(85, 3.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1000, -1.0f, 0.9f, EqFilterType.Peaking),
                EqBandSetting(8500, 3.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 4.5f, 80 to 3.5f, 500 to -0.5f, 1000 to -1f, 4000 to 2f, 10000 to 4f, 16000 to 4.5f),
        ),
        PlaybackEqPreset(
            id = "treble",
            name = "Treble",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(85, 0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(3500, 1.5f, 1.1f, EqFilterType.Peaking),
                EqBandSetting(8000, 4.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 0f, 500 to 0f, 2000 to 1.5f, 6000 to 4f, 12000 to 5.5f, 16000 to 5.5f),
        ),
        PlaybackEqPreset(
            id = "soft_treble",
            name = "Soft Treble",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(85, 0.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(3500, -1.5f, 1.1f, EqFilterType.Peaking),
                EqBandSetting(7500, -3.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 0.5f, 1000 to 0f, 3000 to -1.5f, 8000 to -4f, 16000 to -5f),
        ),
        PlaybackEqPreset(
            id = "clarity",
            name = "Clarity",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(240, -1.5f, 1.2f, EqFilterType.Peaking),
                EqBandSetting(3200, 3.0f, 1.1f, EqFilterType.Peaking),
                EqBandSetting(10000, 2.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 0f, 250 to -1.5f, 1000 to 1f, 3200 to 3.5f, 8000 to 3f, 16000 to 2.5f),
        ),
        PlaybackEqPreset(
            id = "voice",
            name = "Voice",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(90, -2.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1800, 3.5f, 0.9f, EqFilterType.Peaking),
                EqBandSetting(10000, -1.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to -3f, 120 to -1.5f, 500 to 1.5f, 1600 to 4f, 3500 to 3f, 10000 to -1f, 16000 to -2f),
        ),
        PlaybackEqPreset(
            id = "middle",
            name = "Middle",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(85, -1.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(900, 3.5f, 0.85f, EqFilterType.Peaking),
                EqBandSetting(10000, -1.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to -2f, 160 to -0.5f, 800 to 3.5f, 1600 to 3f, 6000 to -1f, 16000 to -2f),
        ),
        PlaybackEqPreset(
            id = "loud",
            name = "Loud",
            preampDb = 3.5f,
            parametric = listOf(
                EqBandSetting(80, 3.0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(2200, 2.0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(9500, 2.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 4f, 80 to 3.5f, 500 to 0.5f, 2000 to 2.5f, 8000 to 3f, 16000 to 3f),
        ),
        PlaybackEqPreset(
            id = "soft",
            name = "Soft",
            preampDb = -0.5f,
            parametric = listOf(
                EqBandSetting(120, 2.0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(2500, -2.5f, 0.9f, EqFilterType.Peaking),
                EqBandSetting(5500, -5.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 2f, 250 to 1.5f, 1000 to -0.5f, 3000 to -3f, 8000 to -6f, 16000 to -7.5f),
        ),
        PlaybackEqPreset(
            id = "tone_low",
            name = "Tone (Low)",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(100, 4.0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1000, 0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(10000, 0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 4.5f, 100 to 3f, 300 to 1f, 1000 to 0f, 16000 to 0f),
        ),
        PlaybackEqPreset(
            id = "tone_high",
            name = "Tone (High)",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(100, 0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1000, 0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(8500, 4.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 0f, 1000 to 0f, 4000 to 2f, 10000 to 4f, 16000 to 4.5f),
        ),
        PlaybackEqPreset(
            id = "tone_low_high",
            name = "Tone (Low & Highs)",
            preampDb = -0.5f,
            parametric = listOf(
                EqBandSetting(100, 3.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1000, 0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(8500, 3.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 4f, 100 to 2.5f, 500 to 0f, 2000 to 0f, 8000 to 3.5f, 16000 to 4f),
        ),
        PlaybackEqPreset(
            id = "pop",
            name = "Pop",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(95, 1.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1600, 2.0f, 1.0f, EqFilterType.Peaking),
                EqBandSetting(9000, 2.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 1f, 100 to 2f, 500 to 0f, 1500 to 2.5f, 4000 to 2f, 12000 to 2f, 16000 to 1.5f),
        ),
        PlaybackEqPreset(
            id = "rock",
            name = "Rock",
            preampDb = -0.5f,
            parametric = listOf(
                EqBandSetting(85, 3.0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(650, -1.5f, 1.1f, EqFilterType.Peaking),
                EqBandSetting(7500, 3.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 3.5f, 100 to 2.5f, 600 to -1.5f, 2500 to 2f, 6000 to 3f, 14000 to 3.5f),
        ),
        PlaybackEqPreset(
            id = "dance",
            name = "Dance",
            preampDb = -1.0f,
            parametric = listOf(
                EqBandSetting(75, 4.0f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(350, -1.5f, 1.2f, EqFilterType.Peaking),
                EqBandSetting(9000, 3.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 5f, 80 to 4.5f, 350 to -1.5f, 1200 to 1f, 4000 to 2.5f, 10000 to 4f, 16000 to 3.5f),
        ),
        PlaybackEqPreset(
            id = "techno",
            name = "Techno",
            preampDb = -1.0f,
            parametric = listOf(
                EqBandSetting(70, 4.5f, 0.8f, EqFilterType.LowShelf),
                EqBandSetting(450, -2.0f, 1.2f, EqFilterType.Peaking),
                EqBandSetting(8000, 4.0f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to 5.5f, 90 to 4f, 400 to -2f, 1000 to 0f, 3500 to 2.5f, 8000 to 4.5f, 16000 to 4f),
        ),
        PlaybackEqPreset(
            id = "live",
            name = "Live",
            preampDb = 0f,
            parametric = listOf(
                EqBandSetting(100, -1.5f, 0.707f, EqFilterType.LowShelf),
                EqBandSetting(1800, 2.5f, 0.9f, EqFilterType.Peaking),
                EqBandSetting(8500, 2.5f, 0.707f, EqFilterType.HighShelf),
            ),
            graphicAnchors = listOf(30 to -2f, 120 to 0f, 500 to 1.5f, 2000 to 3f, 5000 to 2.5f, 10000 to 2.5f, 16000 to 1.5f),
        ),
    )

    fun byId(id: String?): PlaybackEqPreset? = all.firstOrNull { it.id == id }

    fun apply(current: EqConfig, preset: PlaybackEqPreset): EqConfig {
        val count = current.bandCount.takeIf { it in EqConfig.SUPPORTED_BAND_COUNTS } ?: 8
        val graphic = EqConfig.defaultBands24.map { band ->
            band.copy(gainDb = interpolateDb(band.freq, preset.graphicAnchors))
        }
        val active = preset.id != "flat"
        return current.copy(
            enabled = active,
            preampDb = preset.preampDb,
            bandCount = count,
            bands = graphic,
            parametricBands = preset.parametric,
            presetId = preset.id,
        )
    }

    /** Resamples [existing] graphic bands smoothly onto [newCount] bands using log-frequency interpolation. */
    fun resizeGraphicBands(existing: List<EqBandSetting>, newCount: Int): List<EqBandSetting> {
        val anchors = existing.sortedBy { it.freq }.map { it.freq to it.gainDb }
        val template = EqConfig.graphicBandsFor(newCount)
        if (anchors.isEmpty()) return template
        return template.map { b -> b.copy(gainDb = interpolateDb(b.freq, anchors)) }
    }

    private fun interpolateDb(freq: Int, anchors: List<Pair<Int, Float>>): Float {
        if (anchors.isEmpty()) return 0f
        if (freq <= anchors.first().first) return anchors.first().second
        if (freq >= anchors.last().first) return anchors.last().second
        val targetLog = ln(freq.toDouble())
        for (i in 0 until anchors.lastIndex) {
            val (f0, g0) = anchors[i]
            val (f1, g1) = anchors[i + 1]
            if (freq in f0..f1) {
                val l0 = ln(f0.toDouble())
                val l1 = ln(f1.toDouble())
                val t = if (l1 > l0) ((targetLog - l0) / (l1 - l0)).toFloat() else 0f
                return ((g0 + (g1 - g0) * t) * 10f).toInt() / 10f
            }
        }
        return 0f
    }
}
