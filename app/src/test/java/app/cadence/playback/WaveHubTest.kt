package app.cadence.playback

import app.cadence.backend.wave.LiveWave
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveHubTest {
    @Test
    fun publishFileWaveReplacesCurrentTrackAndSurvivesTrackSwitch() {
        val hub = WaveHub()
        val measured = IntArray(LiveWave.SEGMENTS) { (it % 200) + 10 }
        hub.tick(nowUs = 0L, key = "track-1", positionUs = 0L, lengthUs = 10_000_000L, speed = 1f, playing = true)
        val versionBefore = hub.waveVersion.value

        hub.publishFileWave("track-1", measured)
        assertTrue(hub.waveVersion.value > versionBefore)
        assertArrayEquals(measured, hub.waveLevels)

        // Switching away and back immediately restores the cached measured waveform.
        hub.tick(nowUs = 100_000L, key = "track-2", positionUs = 0L, lengthUs = 10_000_000L, speed = 1f, playing = true)
        assertEquals(0, hub.waveLevels[0])

        hub.tick(nowUs = 200_000L, key = "track-1", positionUs = 0L, lengthUs = 10_000_000L, speed = 1f, playing = true)
        assertArrayEquals(measured, hub.waveLevels)
    }
}
