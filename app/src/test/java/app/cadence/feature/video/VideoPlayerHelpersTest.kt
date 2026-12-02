package app.cadence.feature.video

import app.cadence.backend.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoPlayerHelpersTest {
    @Test
    fun clampBrightnessStartsFromSystemWhenAutoAndClampsRange() {
        val fromAuto = VideoPlayerHelpers.nextBrightness(currentWindow = -1f, systemFallback = 0.5f, deltaFraction = 0.25f)
        assertEquals(0.75f, fromAuto, 0.001f)

        val upper = VideoPlayerHelpers.nextBrightness(currentWindow = 0.9f, systemFallback = 0.5f, deltaFraction = 0.4f)
        assertEquals(1f, upper, 0.001f)

        val lower = VideoPlayerHelpers.nextBrightness(currentWindow = 0.1f, systemFallback = 0.5f, deltaFraction = -0.5f)
        assertEquals(0.02f, lower, 0.001f)
    }

    @Test
    fun volumeAccumulatorMapsSmoothlyToIntegerSteps() {
        val (norm1, step1) = VideoPlayerHelpers.nextVolume(currentNorm = 0.5f, maxStep = 15, deltaFraction = 0.1f)
        assertEquals(0.6f, norm1, 0.001f)
        assertEquals(9, step1)

        val (normMax, stepMax) = VideoPlayerHelpers.nextVolume(currentNorm = 0.9f, maxStep = 15, deltaFraction = 0.5f)
        assertEquals(1f, normMax, 0.001f)
        assertEquals(15, stepMax)

        val (normMin, stepMin) = VideoPlayerHelpers.nextVolume(currentNorm = 0.05f, maxStep = 15, deltaFraction = -0.2f)
        assertEquals(0f, normMin, 0.001f)
        assertEquals(0, stepMin)
    }

    @Test
    fun formatSpeedFormatsCleanLabels() {
        assertEquals("0.5x", VideoPlayerHelpers.formatSpeed(0.5f))
        assertEquals("0.75x", VideoPlayerHelpers.formatSpeed(0.75f))
        assertEquals("1x", VideoPlayerHelpers.formatSpeed(1.0f))
        assertEquals("1.25x", VideoPlayerHelpers.formatSpeed(1.25f))
        assertEquals("1.5x", VideoPlayerHelpers.formatSpeed(1.5f))
        assertEquals("2x", VideoPlayerHelpers.formatSpeed(2.0f))
    }

    @Test
    fun activeLyricLineFindsCurrentSyncedLine() {
        val lines = listOf(
            LyricLine(startMs = 2_000L, endMs = 5_000L, text = "First line"),
            LyricLine(startMs = 6_000L, endMs = 9_000L, text = "Second line"),
            LyricLine(startMs = 10_000L, endMs = 14_000L, text = "Third line"),
        )
        assertNull(VideoPlayerHelpers.activeLyricLine(emptyList(), 3_000L))
        assertNull(VideoPlayerHelpers.activeLyricLine(lines, 1_500L))
        assertEquals("First line", VideoPlayerHelpers.activeLyricLine(lines, 2_000L)?.text)
        assertEquals("First line", VideoPlayerHelpers.activeLyricLine(lines, 4_500L)?.text)
        assertNull(VideoPlayerHelpers.activeLyricLine(lines, 5_500L))
        assertEquals("Second line", VideoPlayerHelpers.activeLyricLine(lines, 7_000L)?.text)
        assertEquals("Third line", VideoPlayerHelpers.activeLyricLine(lines, 12_000L)?.text)
    }

    @Test
    fun activeLyricLineAppliesPositiveAndNegativeOffset() {
        val lines = listOf(
            LyricLine(startMs = 2_000L, endMs = 5_000L, text = "First line"),
            LyricLine(startMs = 6_000L, endMs = 9_000L, text = "Second line"),
        )
        // Video has a 5_000ms intro, so at video pos 7_500ms with +5_000ms offset, song pos is 2_500ms -> "First line"
        assertEquals("First line", VideoPlayerHelpers.activeLyricLine(lines, positionMs = 7_500L, offsetMs = 5_000L)?.text)
        assertEquals("Second line", VideoPlayerHelpers.activeLyricLine(lines, positionMs = 11_500L, offsetMs = 5_000L)?.text)
    }

    @Test
    fun cleanVideoTitleStripsOfficialVideoSuffixes() {
        assertEquals("Season of Memories", VideoPlayerHelpers.cleanVideoTitle("Season of Memories (Official Music Video)"))
        assertEquals("DNA", VideoPlayerHelpers.cleanVideoTitle("DNA [Official Video]"))
        assertEquals("Track Name", VideoPlayerHelpers.cleanVideoTitle("Track Name"))
    }
}
