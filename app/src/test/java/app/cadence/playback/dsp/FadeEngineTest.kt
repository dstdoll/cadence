package app.cadence.playback.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FadeEngineTest {
    @Test
    fun fadeInRampsFromZeroToUnity() {
        val fade = FadeEngine(sampleRate = 1000, fadeInSec = 1.0, fadeOutSec = 0.0)
        val first = doubleArrayOf(1.0, 1.0)
        fade.processFrame(first, 2, positionMs = 0.0, durationMs = 10_000.0)
        assertEquals(0.0, first[0], 1e-3)

        val mid = doubleArrayOf(1.0, 1.0)
        fade.processFrame(mid, 2, positionMs = 500.0, durationMs = 10_000.0)
        assertTrue("Expected mid-fade gain near 0.5, got ${mid[0]}", mid[0] in 0.45..0.55)

        val after = doubleArrayOf(1.0, 1.0)
        fade.processFrame(after, 2, positionMs = 1500.0, durationMs = 10_000.0)
        assertEquals(1.0, after[0], 1e-6)
    }

    @Test
    fun fadeOutRampsDownToZeroAtTrackEnd() {
        val fade = FadeEngine(sampleRate = 1000, fadeInSec = 0.0, fadeOutSec = 2.0)
        val before = doubleArrayOf(1.0, 1.0)
        fade.processFrame(before, 2, positionMs = 5_000.0, durationMs = 10_000.0)
        assertEquals(1.0, before[0], 1e-6)

        val mid = doubleArrayOf(1.0, 1.0)
        fade.processFrame(mid, 2, positionMs = 9_000.0, durationMs = 10_000.0)
        assertTrue("Expected mid fade-out gain near 0.5, got ${mid[0]}", mid[0] in 0.45..0.55)

        val end = doubleArrayOf(1.0, 1.0)
        fade.processFrame(end, 2, positionMs = 10_000.0, durationMs = 10_000.0)
        assertEquals(0.0, end[0], 1e-3)
    }
}
