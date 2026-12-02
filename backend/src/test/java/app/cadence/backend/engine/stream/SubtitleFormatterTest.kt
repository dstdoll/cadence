package app.cadence.backend.engine.stream

import app.cadence.backend.model.LyricLine
import app.cadence.backend.model.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFormatterTest {
    private val synced = Lyrics.Synced(
        listOf(
            LyricLine(startMs = 1_250L, endMs = 4_500L, text = "Hello world"),
            LyricLine(startMs = 65_005L, endMs = 70_000L, text = "Second line"),
        ),
    )

    @Test
    fun formatsSrtWithCommaMilliseconds() {
        val srt = SubtitleFormatter.format(synced, "srt")
        assertTrue(srt.contains("1\n00:00:01,250 --> 00:00:04,500\nHello world"))
        assertTrue(srt.contains("2\n00:01:05,005 --> 00:01:10,000\nSecond line"))
    }

    @Test
    fun formatsVttWithHeaderAndDotMilliseconds() {
        val vtt = SubtitleFormatter.format(synced, "vtt")
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:01.250 --> 00:00:04.500\nHello world"))
        assertTrue(vtt.contains("00:01:05.005 --> 00:01:10.000\nSecond line"))
    }

    @Test
    fun formatsLrcAndHandlesEmptyLyrics() {
        val lrc = SubtitleFormatter.format(synced, "lrc")
        assertTrue(lrc.contains("[00:01.25]Hello world"))
        assertEquals("", SubtitleFormatter.format(Lyrics.None, "srt"))
    }
}
