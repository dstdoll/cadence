package app.cadence.playback

import app.cadence.backend.model.MusicVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackStateTest {
    private val sampleVideo = MusicVideo(
        id = "1790168446",
        title = "Season of Memories",
        artist = "GFRIEND",
        durationMs = 195_000L,
        has4K = true,
        hasHDR = false,
        artworkUrl = "https://example.com/cover.jpg",
        previewUrl = "https://example.com/preview.mp4",
        pageUrl = "https://music.apple.com/music-video/1790168446",
    )

    @Test
    fun surfaceOwnerPrioritizesFullscreenThenNowPlayingThenMiniPlayer() {
        assertEquals(
            VideoSurfaceOwner.Fullscreen,
            resolveVideoSurfaceOwner(fullscreenActive = true, nowPlayingExpanded = true, hasActiveVideo = true),
        )
        assertEquals(
            VideoSurfaceOwner.NowPlaying,
            resolveVideoSurfaceOwner(fullscreenActive = false, nowPlayingExpanded = true, hasActiveVideo = true),
        )
        assertEquals(
            VideoSurfaceOwner.MiniPlayer,
            resolveVideoSurfaceOwner(fullscreenActive = false, nowPlayingExpanded = false, hasActiveVideo = true),
        )
        assertEquals(
            VideoSurfaceOwner.None,
            resolveVideoSurfaceOwner(fullscreenActive = false, nowPlayingExpanded = false, hasActiveVideo = false),
        )
    }

    @Test
    fun sessionStateReportsActiveVideoAndClampsProgress() {
        val state = VideoSessionState(
            activeVideo = sampleVideo,
            isPlaying = true,
            positionMs = 100_000L,
            durationMs = 195_000L,
        )
        assertTrue(state.isActive)
        assertEquals(100_000L / 195_000f, state.progress, 0.001f)

        val cleared = state.cleared()
        assertFalse(cleared.isActive)
        assertNull(cleared.activeVideo)
        assertEquals(0f, cleared.progress, 0.001f)
    }
}
