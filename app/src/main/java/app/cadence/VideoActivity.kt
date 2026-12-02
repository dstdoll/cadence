@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.cadence

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cadence.backend.model.MusicVideo
import app.cadence.core.theme.CadenceTheme
import app.cadence.core.theme.isDark
import app.cadence.feature.video.VideoMeta
import app.cadence.feature.video.VideoPlayerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fullscreen music video player Activity sharing [AppContainer.videoPlayer] with MiniPlayer and
 * NowPlaying so minimizing or entering PiP never restarts or re-buffers the stream.
 */
class VideoActivity : ComponentActivity() {
    private var inPip by mutableStateOf(false)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPip()
    }

    fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
                enterPictureInPictureMode()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty()
        val intentVideo = if (videoId.isNotBlank() && intent.hasExtra(EXTRA_TITLE)) {
            MusicVideo(
                id = videoId,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                artist = intent.getStringExtra(EXTRA_ARTIST).orEmpty(),
                durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L),
                has4K = intent.getBooleanExtra(EXTRA_HAS_4K, false),
                hasHDR = intent.getBooleanExtra(EXTRA_HAS_HDR, false),
                artworkUrl = intent.getStringExtra(EXTRA_ARTWORK_URL),
                previewUrl = intent.getStringExtra(EXTRA_PREVIEW_URL),
                pageUrl = intent.getStringExtra(EXTRA_PAGE_URL),
                year = intent.getStringExtra(EXTRA_YEAR)?.toIntOrNull(),
                isExplicit = intent.getBooleanExtra(EXTRA_IS_EXPLICIT, false),
            )
        } else null

        setContent {
            val c = container
            val settings by c.settings.state.collectAsStateWithLifecycle()
            val videoState by c.videoPlayer.state.collectAsStateWithLifecycle()
            val player by c.videoPlayer.playerFlow.collectAsStateWithLifecycle()

            DisposableEffect(Unit) {
                c.videoPlayer.setFullscreenActive(true)
                onDispose { c.videoPlayer.setFullscreenActive(false) }
            }

            LaunchedEffect(videoId) {
                if (videoId.isBlank()) return@LaunchedEffect
                if (videoState.activeVideo?.id != videoId) {
                    val v = intentVideo ?: withContext(Dispatchers.IO) { c.videos.get(videoId) }
                    if (v != null) c.videoPlayer.play(v)
                }
            }

            val active = videoState.activeVideo ?: intentVideo
            val meta = VideoMeta(
                id = active?.id ?: videoId,
                title = active?.title.orEmpty(),
                artist = active?.artist.orEmpty(),
                year = active?.year?.toString().orEmpty(),
                isExplicit = active?.isExplicit ?: false,
                has4K = active?.has4K ?: false,
                hasHDR = active?.hasHDR ?: false,
                previewUrl = active?.previewUrl.orEmpty(),
            )

            CadenceTheme(settings = settings, artworkSeed = null) {
                when {
                    videoState.error != null -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(stringResource(R.string.video_unavailable), color = Color.White, style = MaterialTheme.typography.titleMedium)
                            Text(videoState.error.orEmpty(), color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (!active?.previewUrl.isNullOrBlank()) {
                                    OutlinedButton(onClick = { c.videoPlayer.playPreviewFallback() }) {
                                        Text(stringResource(R.string.video_play_preview))
                                    }
                                }
                                Button(onClick = { finish() }) {
                                    Text(stringResource(R.string.cd_back))
                                }
                            }
                        }
                    }
                    player == null && videoState.buffering -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color.White)
                    }
                    else -> VideoPlayerScreen(
                        meta = meta,
                        player = player,
                        isPlaying = videoState.isPlaying,
                        positionMs = videoState.positionMs,
                        durationMs = videoState.durationMs,
                        videoAspectRatio = videoState.aspectRatio,
                        streamResolution = videoState.resolutionLabel,
                        availableHeights = videoState.availableHeights,
                        videoQuality = settings.videoQuality,
                        subtitleText = videoState.subtitleText,
                        syncedLyrics = videoState.syncedLyrics,
                        lyricsOffsetMs = videoState.lyricsOffsetMs,
                        ambientTopColor = Color(videoState.ambientTopArgb),
                        ambientBottomColor = Color(videoState.ambientBottomArgb),
                        ambientEnabled = settings.videoAmbientMode && !settings.reduceMotion && isDark(settings),
                        useTextureSurface = !videoState.requiresSecureSurface,
                        inPip = inPip,
                        onAmbientSample = { top, bot -> c.videoPlayer.updateAmbient(top, bot) },
                        onNudgeLyricsOffset = { d -> c.videoPlayer.nudgeLyricsOffset(d) },
                        onQualitySelect = { q -> c.videoPlayer.setQuality(q) },
                        onEnterPip = ::enterPip,
                        onClose = { finish() },
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_VIDEO_ID = "video_id"
        const val EXTRA_TITLE = "video_title"
        const val EXTRA_ARTIST = "video_artist"
        const val EXTRA_YEAR = "video_year"
        const val EXTRA_DURATION_MS = "video_duration"
        const val EXTRA_IS_EXPLICIT = "video_explicit"
        const val EXTRA_HAS_4K = "video_4k"
        const val EXTRA_HAS_HDR = "video_hdr"
        const val EXTRA_ARTWORK_URL = "video_artwork"
        const val EXTRA_PREVIEW_URL = "preview_url"
        const val EXTRA_PAGE_URL = "video_page_url"
    }
}
