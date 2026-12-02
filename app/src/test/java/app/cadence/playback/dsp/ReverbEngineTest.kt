package app.cadence.playback.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ReverbEngineTest {
    @Test
    fun zeroMixPassesDrySignalUntouched() {
        val rev = ReverbEngine(sampleRate = 44_100, channels = 2, mix = 0.0, roomSize = 0.6, damping = 0.5)
        assertFalse(rev.active)
        val frame = doubleArrayOf(0.5, -0.25)
        rev.processFrame(frame, 2)
        assertEquals(0.5, frame[0], 1e-9)
        assertEquals(-0.25, frame[1], 1e-9)
    }

    @Test
    fun impulseProducesNonZeroDecayingTailAcrossSampleRates() {
        for (rate in intArrayOf(44_100, 48_000, 96_000)) {
            val rev = ReverbEngine(sampleRate = rate, channels = 2, mix = 0.5, roomSize = 0.7, damping = 0.4)
            assertTrue(rev.active)
            val impulse = doubleArrayOf(1.0, 1.0)
            rev.processFrame(impulse, 2)
            assertTrue("Expected finite output at $rate Hz", impulse[0].isFinite() && impulse[1].isFinite())

            var maxTail = 0.0
            val buf = DoubleArray(2)
            repeat(rate / 2) {
                buf[0] = 0.0; buf[1] = 0.0
                rev.processFrame(buf, 2)
                assertTrue("NaN/Inf in tail at $rate Hz", buf[0].isFinite() && buf[1].isFinite())
                maxTail = maxOf(maxTail, abs(buf[0]), abs(buf[1]))
            }
            assertTrue("Expected audible reverb tail at $rate Hz, got $maxTail", maxTail > 1e-4)
        }
    }

    @Test
    fun resetClearsReverbTail() {
        val rev = ReverbEngine(sampleRate = 44_100, channels = 2, mix = 0.8, roomSize = 0.8, damping = 0.3)
        val f = doubleArrayOf(1.0, 1.0)
        rev.processFrame(f, 2)
        repeat(2000) {
            f[0] = 0.0; f[1] = 0.0
            rev.processFrame(f, 2)
        }
        rev.reset()
        f[0] = 0.0; f[1] = 0.0
        rev.processFrame(f, 2)
        assertEquals(0.0, f[0], 1e-12)
        assertEquals(0.0, f[1], 1e-12)
    }

    @Test
    fun copyStateFromPreservesTailAcrossParameterUpdate() {
        val first = ReverbEngine(sampleRate = 48_000, channels = 2, mix = 0.5, roomSize = 0.7, damping = 0.4)
        val f = doubleArrayOf(1.0, 1.0)
        first.processFrame(f, 2)
        repeat(1500) {
            f[0] = 0.0; f[1] = 0.0
            first.processFrame(f, 2)
        }
        val second = ReverbEngine(sampleRate = 48_000, channels = 2, mix = 0.6, roomSize = 0.75, damping = 0.4)
        second.copyStateFrom(first)
        var energy = 0.0
        repeat(500) {
            f[0] = 0.0; f[1] = 0.0
            second.processFrame(f, 2)
            energy += abs(f[0]) + abs(f[1])
        }
        assertTrue("Expected preserved reverb tail after copyStateFrom", energy > 1e-3)
    }

    @Test
    fun preDelayShiftsReverbOnsetByExpectedMs() {
        val rev = ReverbEngine(sampleRate = 1_000, channels = 2, mix = 0.5, roomSize = 0.6, damping = 0.4, preDelayMs = 50.0)
        val out = Array(100) { DoubleArray(2) }
        out[0][0] = 1.0; out[0][1] = 1.0
        for (i in out.indices) rev.processFrame(out[i], 2)

        for (i in 1 until 50) {
            assertEquals("Expected zero reverb before 50ms pre-delay at sample $i", 0.0, out[i][0], 1e-9)
        }
        var postDelayEnergy = 0.0
        for (i in 50 until 100) postDelayEnergy += abs(out[i][0])
        assertTrue("Expected reverb energy after pre-delay, got $postDelayEnergy", postDelayEnergy > 1e-4)
    }
}
