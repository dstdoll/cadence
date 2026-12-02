package app.cadence.feature.nowplaying

import app.cadence.core.design.colors
import kotlinx.coroutines.launch
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.cadence.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cadence.LocalContainer
import app.cadence.core.design.AddToPlaylistDialog
import app.cadence.core.design.TrackActionsSheet
import app.cadence.core.design.Artwork
import app.cadence.core.design.CoverArt
import app.cadence.core.design.hiResCover
import app.cadence.core.design.LocalNavigator
import app.cadence.backend.model.Lyrics
import app.cadence.backend.model.TrackInfo
import app.cadence.feature.lyrics.LyricsView
import app.cadence.feature.queue.QueueView
import kotlinx.coroutines.delay

enum class PlayerMode { Artwork, Lyrics, Queue, Equ }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NowPlaying(
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    showLiveVideoSurface: Boolean = false,
) {
    val c = LocalContainer.current
    val state by c.player.state.collectAsStateWithLifecycle()
    val videoState by c.videoPlayer.state.collectAsStateWithLifecycle()
    val videoExo by c.videoPlayer.playerFlow.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val activeVideo = videoState.activeVideo
    val info = state.current
    if (activeVideo == null && info == null) return

    var mode by rememberSaveable { mutableStateOf(PlayerMode.Artwork) }
    val clock = rememberPlaybackClock(state.isPlaying, c.player::position)
    val videoClock = rememberPlaybackClock(videoState.isPlaying, c.videoPlayer::position)
    val trackLyrics by produceState<Lyrics>(Lyrics.None, info?.id) {
        value = if (info != null) c.repository.lyrics(info) else Lyrics.None
    }
    val lyrics = if (activeVideo != null) videoState.syncedLyrics else trackLyrics

    // Feed ambient colors from the video's cover palette so even secure L1 surfaces glow richly.
    val videoPalette = app.cadence.core.design.rememberCoverPalette(activeVideo?.artworkUrl)
    LaunchedEffect(videoPalette) {
        if (videoPalette != null && videoPalette != app.cadence.core.design.CoverPalette.NEUTRAL) {
            c.videoPlayer.updateAmbient(
                0xFF000000.toInt() or videoPalette.accent,
                0xFF000000.toInt() or videoPalette.palette.getOrElse(1) { videoPalette.accent },
            )
        }
    }

    // Swallow taps so nothing underneath reacts. Vertical drags anywhere on the sheet move it (see AppShell).
    Box(modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        PlayerBackground()
        if (activeVideo != null) {
            val ambientOn = settings.videoAmbientMode && !settings.reduceMotion && app.cadence.core.theme.isDark(settings)
            app.cadence.feature.video.LiveVideoAmbientEffect(
                enabled = ambientOn && showLiveVideoSurface,
                isPlaying = videoState.isPlaying,
                onSample = { top, bot -> c.videoPlayer.updateAmbient(top, bot) },
            )
            app.cadence.feature.video.VideoAmbientGlow(
                topColor = Color(videoState.ambientTopArgb),
                bottomColor = Color(videoState.ambientBottomArgb),
                enabled = ambientOn,
            )
        }
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth >= 720.dp && maxWidth > maxHeight
            Column(Modifier.fillMaxSize()) {
                if (activeVideo != null) {
                    VideoTopBar(activeVideo, onCollapse)
                } else {
                    TopBar(info!!, state.contextTitle, onCollapse)
                }
                if (wide) {
                    Row(Modifier.weight(1f)) {
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            if (activeVideo != null) {
                                NowPlayingVideoStage(
                                    video = activeVideo,
                                    player = videoExo,
                                    aspectRatio = videoState.aspectRatio,
                                    showLiveVideo = showLiveVideoSurface,
                                    requiresSecureSurface = videoState.requiresSecureSurface,
                                    isPlaying = videoState.isPlaying,
                                )
                            } else {
                                BigArtwork(info!!, state.isPlaying)
                            }
                        }
                        Column(
                            Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = if (mode == PlayerMode.Artwork) Arrangement.Center else Arrangement.Bottom,
                        ) {
                            when (mode) {
                                PlayerMode.Queue -> QueueView(Modifier.weight(1f))
                                PlayerMode.Lyrics -> LyricsView(
                                    lyrics,
                                    if (activeVideo != null) { { (c.videoPlayer.position() - videoState.lyricsOffsetMs).coerceAtLeast(0L) } } else c.player::position,
                                    if (activeVideo != null) videoState.isPlaying else state.isPlaying,
                                    { if (activeVideo != null) c.videoPlayer.seekTo(it) else c.player.seekTo(it) },
                                    settings,
                                    Modifier.weight(1f),
                                )
                                PlayerMode.Equ -> PlaybackEquView(
                                    coverUrl = activeVideo?.artworkUrl ?: info?.album?.cover,
                                    modifier = Modifier.weight(1f),
                                )
                                PlayerMode.Artwork -> Unit
                            }
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                if (activeVideo != null) {
                                    VideoTitleRow(activeVideo)
                                    VideoControls(mode = mode, onMode = { mode = it }, clock = videoClock, showVolume = mode == PlayerMode.Artwork)
                                } else {
                                    TitleRow(info!!)
                                    Controls(mode = mode, onMode = { mode = it }, clock = clock, showVolume = mode == PlayerMode.Artwork)
                                }
                            }
                        }
                    }
                } else {
                    SharedTransitionLayout(Modifier.weight(1f)) {
                        AnimatedContent(mode, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "mode") { m ->
                            val art = Modifier.sharedElement(rememberSharedContentState("art"), this@AnimatedContent)
                            when (m) {
                                PlayerMode.Artwork -> Column(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        if (activeVideo != null) {
                                            NowPlayingVideoStage(
                                                video = activeVideo,
                                                player = videoExo,
                                                aspectRatio = videoState.aspectRatio,
                                                showLiveVideo = showLiveVideoSurface,
                                                requiresSecureSurface = videoState.requiresSecureSurface,
                                                isPlaying = videoState.isPlaying,
                                                modifier = art,
                                            )
                                        } else {
                                            BigArtwork(info!!, state.isPlaying, art)
                                        }
                                    }
                                    if (activeVideo != null) VideoTitleRow(activeVideo) else TitleRow(info!!)
                                }
                                PlayerMode.Lyrics -> Column(Modifier.fillMaxSize()) {
                                    if (activeVideo != null) VideoCompactHeader(activeVideo, art) else CompactHeader(info!!, art)
                                    LyricsView(
                                        lyrics,
                                        if (activeVideo != null) { { (c.videoPlayer.position() - videoState.lyricsOffsetMs).coerceAtLeast(0L) } } else c.player::position,
                                        if (activeVideo != null) videoState.isPlaying else state.isPlaying,
                                        { if (activeVideo != null) c.videoPlayer.seekTo(it) else c.player.seekTo(it) },
                                        settings,
                                        Modifier.weight(1f),
                                    )
                                }
                                PlayerMode.Queue -> Column(Modifier.fillMaxSize()) {
                                    if (activeVideo != null) VideoCompactHeader(activeVideo, art) else CompactHeader(info!!, art)
                                    QueueView(Modifier.weight(1f))
                                }
                                PlayerMode.Equ -> Column(Modifier.fillMaxSize()) {
                                    if (activeVideo != null) VideoCompactHeader(activeVideo, art) else CompactHeader(info!!, art)
                                    PlaybackEquView(
                                        coverUrl = activeVideo?.artworkUrl ?: info?.album?.cover,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    if (activeVideo != null) {
                        VideoControls(mode = mode, onMode = { mode = it }, clock = videoClock, showVolume = mode == PlayerMode.Artwork)
                    } else {
                        Controls(mode = mode, onMode = { mode = it }, clock = clock, showVolume = mode == PlayerMode.Artwork)
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoTopBar(video: app.cadence.backend.model.MusicVideo, onCollapse: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.padding(top = 8.dp).size(36.dp, 4.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)).align(Alignment.CenterHorizontally),
        )
        val text = rememberPlayerTextColors()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.cd_collapse), Modifier.size(32.dp), tint = text.title) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.video_music_videos), style = MaterialTheme.typography.labelSmall, color = text.artist)
                Text(video.title, style = MaterialTheme.typography.labelLarge, color = text.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more_options), tint = text.title) }
        }
    }
    if (menuOpen) {
        app.cadence.feature.video.VideoActionsSheet(video = video, onDismiss = { menuOpen = false }, beforeNavigate = onCollapse)
    }
}

@Composable
private fun NowPlayingVideoStage(
    video: app.cadence.backend.model.MusicVideo,
    player: androidx.media3.exoplayer.ExoPlayer?,
    aspectRatio: Float,
    showLiveVideo: Boolean,
    requiresSecureSurface: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scale by animateFloatAsState(if (isPlaying) 1f else 0.94f, spring(0.68f, Spring.StiffnessLow), label = "vidScale")
    val ratio = aspectRatio.coerceIn(0.45f, 2.5f)
    val bg = MaterialTheme.colorScheme.surfaceContainerLowest
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .aspectRatio(ratio)
            .shadow(if (isPlaying) 24.dp else 8.dp, RoundedCornerShape(24.dp))
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        if (showLiveVideo && player != null) {
            androidx.media3.ui.compose.PlayerSurface(
                player = player,
                surfaceType = if (requiresSecureSurface) androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW else androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Artwork(
                key = video.id,
                colors = listOf("#1C1C22", "#2C2C34"),
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(24.dp),
                coverUrl = video.artworkUrl,
            )
        }
        // Smooth faded gradient transition blending top and bottom edges into NowPlaying's background.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to bg.copy(alpha = 0.28f),
                        0.16f to Color.Transparent,
                        0.82f to Color.Transparent,
                        1f to bg.copy(alpha = 0.42f),
                    ),
                ),
        )
        IconButton(
            onClick = {
                context.startActivity(
                    Intent(context, app.cadence.VideoActivity::class.java).apply {
                        putExtra(app.cadence.VideoActivity.EXTRA_VIDEO_ID, video.id)
                    },
                )
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp)
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.52f)),
        ) {
            Icon(Icons.Rounded.Fullscreen, stringResource(R.string.video_action_fullscreen), tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun VideoTitleRow(video: app.cadence.backend.model.MusicVideo) {
    val text = rememberPlayerTextColors()
    Row(
        Modifier.fillMaxWidth().padding(start = PlayerGutter, end = PlayerGutter, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(video.title, style = MaterialTheme.typography.headlineSmall, color = text.title, maxLines = 1, modifier = Modifier.basicMarquee())
            Text(video.artist, style = MaterialTheme.typography.titleMedium, color = text.artist, maxLines = 1)
        }
    }
}

@Composable
private fun VideoCompactHeader(video: app.cadence.backend.model.MusicVideo, artModifier: Modifier) {
    val text = rememberPlayerTextColors()
    Row(
        Modifier.fillMaxWidth().padding(start = PlayerGutter, end = PlayerGutter, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(artModifier.size(width = 76.dp, height = 48.dp)) {
            Artwork(video.id, listOf("#1C1C22", "#2C2C34"), Modifier.fillMaxSize(), RoundedCornerShape(10.dp), coverUrl = video.artworkUrl)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(video.title, style = MaterialTheme.typography.titleMedium, color = text.title, maxLines = 1, modifier = Modifier.basicMarquee())
            Text(video.artist, style = MaterialTheme.typography.bodyMedium, color = text.artist, maxLines = 1)
        }
    }
}

@Composable
private fun VideoControls(
    mode: PlayerMode,
    onMode: (PlayerMode) -> Unit,
    clock: androidx.compose.runtime.State<Long>,
    showVolume: Boolean,
) {
    val c = LocalContainer.current
    val vp = c.videoPlayer
    val vState by vp.state.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val video = vState.activeVideo ?: return
    val fakeAudioState = remember(vState.isPlaying, vState.durationMs) {
        app.cadence.playback.PlayerState(isPlaying = vState.isPlaying, durationMs = vState.durationMs)
    }
    var qualitySheetOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        SeekBar(
            clock = clock,
            durationMs = vState.durationMs,
            isPlaying = vState.isPlaying,
            onSeek = { vp.seekTo(it) },
            waveStyle = settings.waveStyle,
            neonAccent = Color(vState.ambientTopArgb),
        ) {
            if (settings.showQuality) {
                val videoPart = vState.resolutionLabel.ifBlank { "HD" }
                val audioShort = vState.audioFormatLabel.substringBefore(" ·").ifBlank { "" }
                val pillLabel = if (audioShort.isNotBlank()) "$videoPart · $audioShort" else videoPart
                val pillColor = MaterialTheme.colorScheme.onSurfaceVariant
                Row(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(CircleShape)
                        .background(pillColor.copy(alpha = 0.12f))
                        .clickable(onClickLabel = stringResource(R.string.quality_details)) { qualitySheetOpen = true }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.HighQuality,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = pillColor,
                    )
                    Text(
                        text = pillLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = pillColor,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        TransportControls(
            state = fakeAudioState,
            onToggle = vp::togglePlay,
            onPrev = { vp.skipBy(-10_000L) },
            onNext = { vp.skipBy(10_000L) },
            onShuffle = {},
            onRepeat = {},
        )
        AnimatedVisibility(showVolume) { VolumeSlider(Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(12.dp))
        PlayerToolbar(mode, onMode)
    }
    if (qualitySheetOpen) {
        VideoQualitySheet(
            availableHeights = vState.availableHeights,
            resolutionLabel = vState.resolutionLabel,
            audioFormatLabel = vState.audioFormatLabel,
            selectedQuality = settings.videoQuality,
            onSelectQuality = { q ->
                vp.setQuality(q)
                qualitySheetOpen = false
            },
            onDismiss = { qualitySheetOpen = false },
        )
    }
}

@Composable
private fun VideoQualitySheet(
    availableHeights: List<Int>,
    resolutionLabel: String,
    audioFormatLabel: String,
    selectedQuality: String,
    onSelectQuality: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val dynamicOptions = remember(availableHeights) {
        app.cadence.feature.video.VideoPlayerHelpers.availableQualityOptions(availableHeights)
    }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.set_video_quality), style = MaterialTheme.typography.titleLarge)
            val streamSummary = listOfNotNull(
                resolutionLabel.takeIf { it.isNotBlank() },
                audioFormatLabel.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (streamSummary.isNotBlank()) {
                Text(
                    text = streamSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dynamicOptions.forEach { q ->
                    val on = q == selectedQuality
                    val label = when (q) {
                        "max" -> "4K (${stringResource(R.string.set_video_max)})"
                        "1080" -> "1080p"
                        "720" -> "720p"
                        else -> stringResource(R.string.set_video_auto)
                    }
                    androidx.compose.material3.FilterChip(
                        selected = on,
                        onClick = { onSelectQuality(q) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBar(info: TrackInfo, contextTitle: String?, onCollapse: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.padding(top = 8.dp).size(36.dp, 4.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)).align(Alignment.CenterHorizontally),
        )
        // Icons and text share the readable-on-background treatment, so they stay legible on dark covers.
        val text = rememberPlayerTextColors()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.cd_collapse), Modifier.size(32.dp), tint = text.title) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.player_playing_from), style = MaterialTheme.typography.labelSmall, color = text.artist)
                Text(contextTitle ?: info.album.title, style = MaterialTheme.typography.labelLarge, color = text.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OverflowMenu(info, onCollapse, tint = text.title)
        }
    }
}

@Composable
private fun OverflowMenu(info: TrackInfo, onCollapse: () -> Unit, tint: androidx.compose.ui.graphics.Color) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more_options), tint = tint) }
    if (open) TrackActionsSheet(info, onDismiss = { open = false }, fromPlayer = true, beforeNavigate = onCollapse)
}

/** Large cover that relaxes (shrinks) while paused and springs back when music resumes. */
@Composable
private fun BigArtwork(info: TrackInfo, isPlaying: Boolean, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (isPlaying) 1f else 0.82f, spring(0.62f, Spring.StiffnessLow), label = "art")
    val c = LocalContainer.current
    val settings by c.settings.state.collectAsStateWithLifecycle()
    // The neon takes the cover's own colours, read from its pixels as the desktop visualiser does. Until the
    // cover has been analysed, Apple's palette lifted towards white stands in.
    val coverPalette = app.cadence.core.design.rememberCoverPalette(info.album.cover)
    val fallbackNeon = remember(info.album.colors) {
        info.album.colors.mapNotNull { hex -> runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(hex)) }.getOrNull() }
            .ifEmpty { listOf(androidx.compose.ui.graphics.Color.White) }.map { lerpToWhite(it, 0.35f) }
    }
    val neonColors = remember(coverPalette, fallbackNeon) { coverPalette?.colors() ?: fallbackNeon }
    Box(
        // The vertical padding is the room the neon's wave and halo have to grow into. At 12.dp it
        // was half the horizontal gutter, so the wave had space at the sides and was cut off flat
        // against the top and bottom edges. It matches the gutter now.
        modifier.padding(horizontal = PlayerGutter, vertical = PlayerGutter).graphicsLayer { scaleX = scale; scaleY = scale }
            .neonTube(settings.waveStyle == app.cadence.state.settings.WaveStyle.Neon, c.wave, isPlaying, neonColors, 28.dp),
    ) {
        CoverArt(
            info.album.id, info.album.colors, info.album.motion, animate = isPlaying,
            // No fillMaxWidth: it fixed minWidth==maxWidth and overrode CoverArt's aspectRatio(1f),
            // so on a short window the artwork overflowed over the title.
            modifier = Modifier.shadow(if (isPlaying) 24.dp else 8.dp, RoundedCornerShape(28.dp)),
            shape = RoundedCornerShape(28.dp),
            coverUrl = hiResCover(info.album.cover),
        )
    }
}

/** Title and artist colours measured against the player's actual background (see PlayerContrast). */
@Composable
private fun rememberPlayerTextColors(): PlayerTextColors {
    val cs = MaterialTheme.colorScheme
    return remember(cs.onSurface, cs.onSurfaceVariant, cs.surfaceContainerLowest, cs.primaryContainer, cs.tertiaryContainer, cs.secondaryContainer) {
        playerTextColors(cs)
    }
}

@Composable
private fun TitleRow(info: TrackInfo) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val lib by c.library.state.collectAsStateWithLifecycle()
    val playerState by c.player.state.collectAsStateWithLifecycle()
    val fav = lib.isFavorite(info.id, c.repository.favoriteTrackIds)
    Row(Modifier.fillMaxWidth().padding(start = PlayerGutter, end = PlayerGutter - IconInset, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val text = rememberPlayerTextColors()
            Text(playerState.liveNowPlaying ?: info.track.title, style = MaterialTheme.typography.headlineSmall, color = text.title, maxLines = 1, modifier = Modifier.basicMarquee())
            Text(
                info.artist.name, style = MaterialTheme.typography.titleMedium, color = text.artist,
                maxLines = 1, modifier = Modifier.clickable { nav.artist(info.artist.id) },
            )
        }
        FavoriteButton(fav) {
            val next = !fav
            c.library.update { it.toggleFavorite(info.id, c.settings.state.value.addFavoritesToLibrary, c.repository.favoriteTrackIds) }
            c.scope.launch { c.repository.setFavorite(info.id, next) }
        }
    }
}

@Composable
private fun FavoriteButton(fav: Boolean, onToggle: () -> Unit) {
    val pop by animateFloatAsState(if (fav) 1f else 0f, spring(0.35f, Spring.StiffnessMediumLow), label = "fav")
    IconToggleButton(fav, { onToggle() }) {
        Icon(
            if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, stringResource(if (fav) R.string.cd_unfavorite else R.string.cd_favorite),
            tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { val s = 1f + 0.25f * pop * (1f - pop) * 4f; scaleX = s; scaleY = s },
        )
    }
}

@Composable
private fun CompactHeader(info: TrackInfo, artModifier: Modifier) {
    val c = LocalContainer.current
    val lib by c.library.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(start = PlayerGutter, end = PlayerGutter - IconInset, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(artModifier.size(64.dp)) { Artwork(info.album.id, info.album.colors, Modifier.size(64.dp), RoundedCornerShape(14.dp), coverUrl = info.album.cover) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            val text = rememberPlayerTextColors()
            Text(info.track.title, style = MaterialTheme.typography.titleMedium, color = text.title, maxLines = 1, modifier = Modifier.basicMarquee())
            Text(info.artist.name, style = MaterialTheme.typography.bodyMedium, color = text.artist, maxLines = 1)
        }
        val fav = lib.isFavorite(info.id, c.repository.favoriteTrackIds)
        FavoriteButton(fav) {
            val next = !fav
            c.library.update { it.toggleFavorite(info.id, c.settings.state.value.addFavoritesToLibrary, c.repository.favoriteTrackIds) }
            c.scope.launch { c.repository.setFavorite(info.id, next) }
        }
    }
}

@Composable
private fun Controls(mode: PlayerMode, onMode: (PlayerMode) -> Unit, clock: androidx.compose.runtime.State<Long>, showVolume: Boolean) {
    val c = LocalContainer.current
    val p = c.player
    val state by p.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val settings by c.settings.state.collectAsStateWithLifecycle()
        // The neon bar's gradient ends in the cover's accent (same palette as the neon tube).
        val coverPalette = app.cadence.core.design.rememberCoverPalette(state.current?.album?.cover)
        val neonAccent = coverPalette?.let { androidx.compose.ui.graphics.Color(0xFF000000.toInt() or it.accent) }
        SeekBar(clock, state.durationMs, state.isPlaying, { p.seekTo(it) }, waveStyle = settings.waveStyle, neonAccent = neonAccent) {
            val f = state.format
            if (settings.showQuality && f != null) QualityBadge(f)
        }
        Spacer(Modifier.height(12.dp))
        TransportControls(state, p::togglePlay, p::previous, p::next, p::toggleShuffle, p::cycleRepeat)
        AnimatedVisibility(showVolume) { VolumeSlider(Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(12.dp))
        PlayerToolbar(mode, onMode)
    }
}

@Composable
private fun PlayerToolbar(mode: PlayerMode, onMode: (PlayerMode) -> Unit) {
    val context = LocalContext.current
    val c = LocalContainer.current
    val p = c.player
    val state by p.state.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    var sleepMenu by remember { mutableStateOf(false) }
    val swipeModifier = Modifier.pointerInput(mode) {
        var totalDy = 0f
        detectVerticalDragGestures(
            onDragStart = { totalDy = 0f },
            onVerticalDrag = { _, dragAmount ->
                totalDy += dragAmount
                if (totalDy < -48f && mode != PlayerMode.Equ) {
                    onMode(PlayerMode.Equ)
                    totalDy = 0f
                }
            },
        )
    }
    HorizontalFloatingToolbar(expanded = true, modifier = swipeModifier) {
        IconToggleButton(mode == PlayerMode.Lyrics, { onMode(if (it) PlayerMode.Lyrics else PlayerMode.Artwork) }) {
            Icon(Icons.Rounded.Lyrics, stringResource(R.string.player_lyrics))
        }
        IconButton(onClick = {
            val shown = Build.VERSION.SDK_INT >= 34 && MediaRouter2.getInstance(context).showSystemOutputSwitcher()
            if (!shown) context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Icon(Icons.Rounded.SpeakerGroup, stringResource(R.string.player_output_device)) }
        Box {
            IconToggleButton(state.sleepAtMs != null, { sleepMenu = true }) {
                Icon(if (state.sleepAtMs != null) Icons.Rounded.Bedtime else Icons.Outlined.Bedtime, stringResource(R.string.player_sleep_timer))
            }
            SleepMenu(sleepMenu, state.sleepAtMs, { sleepMenu = false }) { p.sleepIn(it) }
        }
        IconToggleButton(
            checked = mode == PlayerMode.Equ || settings.dspEq.enabled || settings.playbackEffects.isActive,
            onCheckedChange = { onMode(if (mode == PlayerMode.Equ) PlayerMode.Artwork else PlayerMode.Equ) },
        ) {
            Icon(Icons.Rounded.Equalizer, stringResource(R.string.player_playback_equ))
        }
        IconToggleButton(mode == PlayerMode.Queue, { onMode(if (it) PlayerMode.Queue else PlayerMode.Artwork) }) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.player_queue))
        }
    }
}

@Composable
private fun SleepMenu(open: Boolean, sleepAt: Long?, onDismiss: () -> Unit, onPick: (Int?) -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(open, sleepAt) { while (open && sleepAt != null) { now = System.currentTimeMillis(); delay(1_000) } }
    DropdownMenu(open, onDismiss, shape = RoundedCornerShape(16.dp)) {
        if (sleepAt != null) {
            val left = ((sleepAt - now) / 1000).coerceAtLeast(0)
            Text(
                stringResource(R.string.player_sleep_countdown, left / 60, left % 60),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(180.dp),
            )
            DropdownMenuItem({ Text(stringResource(R.string.player_sleep_off)) }, { onPick(null); onDismiss() })
        }
        DropdownMenuItem({ Text(stringResource(R.string.player_sleep_end_of_song)) }, { onPick(0); onDismiss() })
        listOf(5, 15, 30, 60).forEach { m -> DropdownMenuItem({ Text(pluralStringResource(R.plurals.minutes, m, m)) }, { onPick(m); onDismiss() }) }
    }
}
