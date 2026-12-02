package app.cadence.state.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackEffectsConfigTest {
    @Test
    fun defaultConfigIsInactiveWithUnitySpeedAndPitch() {
        val cfg = PlaybackEffectsConfig()
        val eq = EqConfig()
        assertFalse(cfg.isActive)
        assertEquals(1f, cfg.speed.speed, 1e-6f)
        assertEquals(1f, cfg.speed.effectivePitch, 1e-6f)
        assertTrue(cfg.speed.linkPitchToSpeed)
        assertEquals(8, eq.bandCount)
        assertEquals(24, EqConfig.defaultBands24.size)
        assertTrue(EqConfig.defaultParametricBands.isNotEmpty())
    }

    @Test
    fun allBuiltInPresetsPopulateParametricAndFull24BandGraphicCurve() {
        val expectedIds = listOf(
            "flat", "bass", "bass_treble", "treble", "clarity", "bass_plus", "dance",
            "rock", "live", "middle", "pop", "punchy_bass", "soft", "soft_treble",
            "soft_bass", "loud", "techno", "voice", "tone_low_high", "tone_low", "tone_high",
        )
        assertEquals(expectedIds.size, PlaybackEqPresets.all.size)
        for (id in expectedIds) {
            val preset = PlaybackEqPresets.byId(id)
            assertTrue("Missing preset $id", preset != null)
            val base = PlaybackEqPresets.apply(EqConfig(bandCount = 16), preset!!)
            assertEquals(24, base.bands.size)
            assertTrue("Expected parametric bands for $id", base.parametricBands.isNotEmpty())
            // Changing visible slider count (e.g. 16 -> 8) must NOT alter the 24-band audio curve
            val narrowedView = base.copy(bandCount = 8)
            assertEquals(base.bands, narrowedView.bands)
            assertEquals(8, EqConfig.visibleIndicesFor(8).size)
            assertEquals(12, EqConfig.visibleIndicesFor(12).size)
            assertEquals(16, EqConfig.visibleIndicesFor(16).size)
            assertEquals(24, EqConfig.visibleIndicesFor(24).size)
        }
        val loud = PlaybackEqPresets.apply(EqConfig(), PlaybackEqPresets.byId("loud")!!)
        assertTrue("Expected positive preamp for Loud preset", loud.preampDb > 0f)
    }

    @Test
    fun linkedPitchFollowsSpeedAndClampsToValidRange() {
        val slowed = PlaybackSpeedConfig(speed = 0.75f, pitch = 1.2f, linkPitchToSpeed = true)
        assertEquals(0.75f, slowed.effectivePitch, 1e-6f)

        val unlinked = PlaybackSpeedConfig(speed = 1.5f, pitch = 0.9f, linkPitchToSpeed = false)
        assertEquals(0.9f, unlinked.effectivePitch, 1e-6f)

        val outOfBounds = PlaybackSpeedConfig(speed = 5.0f, pitch = 0.1f, linkPitchToSpeed = true)
        assertEquals(2.0f, outOfBounds.clampedSpeed, 1e-6f)
        assertEquals(2.0f, outOfBounds.effectivePitch, 1e-6f)
    }

    @Test
    fun isActiveReflectsAnyEnabledEffectOrNonUnitySpeed() {
        assertFalse(PlaybackEffectsConfig(speed = PlaybackSpeedConfig(enabled = false, speed = 0.85f)).isActive)
        assertTrue(PlaybackEffectsConfig(speed = PlaybackSpeedConfig(enabled = true, speed = 0.85f)).isActive)
        assertTrue(PlaybackEffectsConfig(speed = PlaybackSpeedConfig(enabled = true, pitch = 1.1f, linkPitchToSpeed = false)).isActive)
        assertTrue(PlaybackEffectsConfig(filter = FilterConfig(enabled = true)).isActive)
        assertTrue(PlaybackEffectsConfig(reverb = ReverbConfig(enabled = true)).isActive)
        assertTrue(PlaybackEffectsConfig(echo = EchoConfig(enabled = true)).isActive)
        assertTrue(PlaybackEffectsConfig(fade = FadeConfig(enabled = true)).isActive)
    }
}
