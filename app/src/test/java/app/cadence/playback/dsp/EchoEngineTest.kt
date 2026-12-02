package app.cadence.playback.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EchoEngineTest {
    @Test
    fun zeroMixPassesDrySignalUntouched() {
        val echo = EchoEngine(sampleRate = 44_100, channels = 2, delayMs = 200, feedback = 0.5, mix = 0.0, pingPong = false)
        assertFalse(echo.active)
        val frame = doubleArrayOf(0.4, -0.6)
        echo.processFrame(frame, 2)
        assertEquals(0.4, frame[0], 1e-9)
        assertEquals(-0.6, frame[1], 1e-9)
    }

    @Test
    fun impulseAppearsAtExpectedDelayAndDecays() {
        val rate = 1000
        val delayMs = 100
        val echo = EchoEngine(sampleRate = rate, channels = 2, delayMs = delayMs, feedback = 0.5, mix = 0.5, pingPong = false)
        assertTrue(echo.active)

        val out = Array(350) { DoubleArray(2) }
        out[0][0] = 1.0
        out[0][1] = 1.0
        for (i in out.indices) echo.processFrame(out[i], 2)

        for (i in 1 until 100) {
            assertEquals("Expected silence before delay at sample $i", 0.0, out[i][0], 1e-9)
        }
        assertTrue("Expected first echo at sample 100", out[100][0] > 0.1)
        assertTrue("Expected second echo at sample 200 smaller than first", out[200][0] > 0.02 && out[200][0] < out[100][0])
    }

    @Test
    fun pingPongAlternatesBetweenLeftAndRight() {
        val rate = 1000
        val echo = EchoEngine(sampleRate = rate, channels = 2, delayMs = 50, feedback = 0.6, mix = 0.5, pingPong = true)
        val out = Array(150) { DoubleArray(2) }
        // Feed impulse on Left channel only
        out[0][0] = 1.0
        out[0][1] = 0.0
        for (i in out.indices) echo.processFrame(out[i], 2)

        assertTrue("First ping-pong echo should land on Right", abs(out[50][1]) > 0.1)
        assertEquals("Left should have no direct ping-pong on first tap", 0.0, out[50][0], 1e-9)
        assertTrue("Second ping-pong echo should return to Left", abs(out[100][0]) > 0.02)
    }

    @Test
    fun resetClearsDelayBuffer() {
        val echo = EchoEngine(sampleRate = 1000, channels = 2, delayMs = 50, feedback = 0.6, mix = 0.5, pingPong = false)
        val f = doubleArrayOf(1.0, 1.0)
        echo.processFrame(f, 2)
        echo.reset()
        repeat(60) {
            f[0] = 0.0; f[1] = 0.0
            echo.processFrame(f, 2)
            assertEquals(0.0, f[0], 1e-12)
            assertEquals(0.0, f[1], 1e-12)
        }
    }
}
