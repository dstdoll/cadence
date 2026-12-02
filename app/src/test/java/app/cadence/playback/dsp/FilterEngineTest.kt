package app.cadence.playback.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FilterEngineTest {
    private fun rmsOfTone(filter: FilterEngine, freqHz: Double, sampleRate: Int = 48_000): Double {
        val n = sampleRate / 4
        var sumSq = 0.0
        val f = DoubleArray(2)
        for (i in 0 until n) {
            val s = sin(2.0 * PI * freqHz * i / sampleRate)
            f[0] = s; f[1] = s
            filter.processFrame(f, 2)
            if (i >= n / 2) sumSq += f[0] * f[0]
        }
        return kotlin.math.sqrt(sumSq / (n / 2))
    }

    @Test
    fun lowPassAttenuatesHighFrequenciesWhilePassingLows() {
        val lpLow = FilterEngine(48_000, 2, FilterMode.LowPass, cutoffHz = 500.0, q = 0.707)
        val lpHigh = FilterEngine(48_000, 2, FilterMode.LowPass, cutoffHz = 500.0, q = 0.707)
        val lowRms = rmsOfTone(lpLow, 100.0)
        val highRms = rmsOfTone(lpHigh, 8_000.0)
        assertTrue("Expected low frequency to pass ($lowRms)", lowRms > 0.6)
        assertTrue("Expected high frequency to be attenuated ($highRms)", highRms < 0.05)
    }

    @Test
    fun highPassAttenuatesLowFrequenciesWhilePassingHighs() {
        val hpLow = FilterEngine(48_000, 2, FilterMode.HighPass, cutoffHz = 2_000.0, q = 0.707)
        val hpHigh = FilterEngine(48_000, 2, FilterMode.HighPass, cutoffHz = 2_000.0, q = 0.707)
        val lowRms = rmsOfTone(hpLow, 100.0)
        val highRms = rmsOfTone(hpHigh, 8_000.0)
        assertTrue("Expected low frequency to be attenuated ($lowRms)", lowRms < 0.05)
        assertTrue("Expected high frequency to pass ($highRms)", highRms > 0.6)
    }

    @Test
    fun resetClearsFilterState() {
        val f = FilterEngine(48_000, 2, FilterMode.LowPass, cutoffHz = 1_000.0, q = 2.0)
        val buf = doubleArrayOf(1.0, 1.0)
        f.processFrame(buf, 2)
        f.reset()
        buf[0] = 0.0; buf[1] = 0.0
        f.processFrame(buf, 2)
        assertEquals(0.0, abs(buf[0]), 1e-12)
        assertEquals(0.0, abs(buf[1]), 1e-12)
    }
}
