@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.cadence.feature.video

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ClosedCaptionOff
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import app.cadence.R
import app.cadence.backend.model.LyricLine
import app.cadence.backend.model.Lyrics
import app.cadence.core.design.formatTime
import app.cadence.core.theme.cadenceGlassTint
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Pure helper math for gesture brightness/volume, speed labels, and synced lyric lookup. */
object VideoPlayerHelpers {
    val speedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    val qualityOptions = listOf("auto", "max", "1080", "720")

    fun availableQualityOptions(heights: List<Int>): List<String> = buildList {
        add("auto")
        if (heights.any { it >= 2160 }) add("max")
        if (heights.any { it >= 1080 }) add("1080")
        if (heights.any { it >= 720 }) add("720")
    }

    fun nextBrightness(currentWindow: Float, systemFallback: Float, deltaFraction: Float): Float {
        val base = if (currentWindow < 0f) systemFallback.coerceIn(0.02f, 1f) else currentWindow
        return (base + deltaFraction).coerceIn(0.02f, 1f)
    }

    fun nextVolume(currentNorm: Float, maxStep: Int, deltaFraction: Float): Pair<Float, Int> {
        val next = (currentNorm + deltaFraction).coerceIn(0f, 1f)
        val step = (next * maxStep.coerceAtLeast(1)).roundToInt().coerceIn(0, maxStep.coerceAtLeast(0))
        return next to step
    }

    fun formatSpeed(speed: Float): String = when {
        speed == 1.0f -> "1x"
        speed == 2.0f -> "2x"
        else -> "${speed}x"
    }

    fun activeLyricLine(lines: List<LyricLine>, positionMs: Long, offsetMs: Long = 0L): LyricLine? {
        if (lines.isEmpty()) return null
        val adjusted = positionMs - offsetMs
        return lines.lastOrNull { adjusted >= it.startMs && (it.endMs <= it.startMs || adjusted <= it.endMs) }
    }

    fun cleanVideoTitle(title: String): String = title
        .replace(Regex("""\s*[\[(](?:official\s+)?(?:music\s+)?video[\])]""", RegexOption.IGNORE_CASE), "")
        .trim()
}

data class VideoMeta(
    val id: String,
    val title: String,
    val artist: String,
    val year: String = "",
    val isExplicit: Boolean = false,
    val has4K: Boolean = false,
    val hasHDR: Boolean = false,
    val previewUrl: String = "",
)

private enum class OsdKind { Brightness, Volume }

@Composable
fun VideoPlayerScreen(
    meta: VideoMeta,
    player: ExoPlayer?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    videoAspectRatio: Float = 16f / 9f,
    streamResolution: String,
    availableHeights: List<Int> = emptyList(),
    videoQuality: String,
    subtitleText: String,
    syncedLyrics: Lyrics,
    lyricsOffsetMs: Long = 0L,
    ambientTopColor: Color = Color(0xFF121216),
    ambientBottomColor: Color = Color(0xFF121216),
    ambientEnabled: Boolean = false,
    useTextureSurface: Boolean = false,
    inPip: Boolean,
    onAmbientSample: (Int, Int) -> Unit = { _, _ -> },
    onNudgeLyricsOffset: (Long) -> Unit = {},
    onQualitySelect: (String) -> Unit,
    onEnterPip: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var hudVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var fillCrop by remember { mutableStateOf(false) }
    var ccOn by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedPicker by remember { mutableStateOf(false) }
    var showQualityPicker by remember { mutableStateOf(false) }
    var hudInteractionTick by remember { mutableIntStateOf(0) }

    var osdKind by remember { mutableStateOf<OsdKind?>(null) }
    var osdFraction by remember { mutableFloatStateOf(0.5f) }
    var seekFeedback by remember { mutableStateOf<String?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    // Auto-hide HUD after 3.5s while playing.
    LaunchedEffect(hudVisible, isPlaying, hudInteractionTick, showSpeedPicker, showQualityPicker) {
        if (hudVisible && isPlaying && !showSpeedPicker && !showQualityPicker) {
            delay(3500)
            hudVisible = false
        }
    }

    LaunchedEffect(seekFeedback) {
        if (seekFeedback != null) {
            delay(700)
            seekFeedback = null
        }
    }

    val activeLyric = remember(syncedLyrics, positionMs, ccOn, lyricsOffsetMs) {
        if (!ccOn) null
        else when (syncedLyrics) {
            is Lyrics.Synced -> VideoPlayerHelpers.activeLyricLine(syncedLyrics.lines, positionMs, lyricsOffsetMs)?.text
            is Lyrics.Plain -> null
            is Lyrics.None -> null
        }
    }
    val displayedCaption = if (ccOn) subtitleText.ifBlank { activeLyric.orEmpty() } else ""

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        if (ambientEnabled && !inPip) {
            LiveVideoAmbientEffect(
                enabled = true,
                isPlaying = isPlaying,
                onSample = onAmbientSample,
            )
            VideoAmbientGlow(
                topColor = ambientTopColor,
                bottomColor = ambientBottomColor,
                enabled = true,
            )
        }
        if (player != null) {
            val containerRatio = widthPx / heightPx
            val ratio = videoAspectRatio.coerceIn(0.25f, 4f)
            val fitWidth = if (fillCrop) containerRatio > ratio else containerRatio <= ratio
            val surfaceModifier = if (fitWidth) {
                Modifier.fillMaxWidth().aspectRatio(ratio)
            } else {
                Modifier.fillMaxHeight().aspectRatio(ratio)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                PlayerSurface(
                    player = player,
                    surfaceType = if (useTextureSurface) androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW else SURFACE_TYPE_SURFACE_VIEW,
                    modifier = surfaceModifier,
                )
            }
        } else {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        // Gesture overlay (disabled during PiP).
        if (!inPip) {
            var dragVolumeNorm by remember { mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume) }
            var dragBrightness by remember { mutableFloatStateOf(-1f) }
            val systemBrightnessFallback = remember(context) {
                runCatching {
                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                }.getOrDefault(0.5f).coerceIn(0.02f, 1f)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(locked, player, widthPx) {
                        detectTapGestures(
                            onTap = {
                                hudVisible = !hudVisible
                                showSpeedPicker = false
                                showQualityPicker = false
                                hudInteractionTick++
                            },
                            onDoubleTap = { offset ->
                                if (locked || player == null) return@detectTapGestures
                                val forward = offset.x > widthPx * 0.5f
                                val deltaMs = if (forward) 10_000L else -10_000L
                                val next = (player.currentPosition + deltaMs).coerceIn(0L, player.duration.coerceAtLeast(0L))
                                player.seekTo(next)
                                seekFeedback = if (forward) "+10s" else "-10s"
                                hudInteractionTick++
                            },
                        )
                    }
                    .pointerInput(locked, heightPx) {
                        if (locked) return@pointerInput
                        var activeKind: OsdKind? = null
                        detectVerticalDragGestures(
                            onDragStart = { start ->
                                activeKind = if (start.x < widthPx * 0.5f) OsdKind.Brightness else OsdKind.Volume
                                if (activeKind == OsdKind.Volume) {
                                    dragVolumeNorm = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
                                    osdFraction = dragVolumeNorm
                                } else {
                                    val win = activity?.window?.attributes?.screenBrightness ?: -1f
                                    dragBrightness = if (win < 0f) systemBrightnessFallback else win
                                    osdFraction = dragBrightness
                                }
                                osdKind = activeKind
                            },
                            onDragEnd = {
                                osdKind = null
                                activeKind = null
                            },
                            onDragCancel = {
                                osdKind = null
                                activeKind = null
                            },
                        ) { change, dy ->
                            change.consume()
                            val delta = -dy / (heightPx * 0.55f)
                            when (activeKind) {
                                OsdKind.Brightness -> {
                                    val next = VideoPlayerHelpers.nextBrightness(dragBrightness, systemBrightnessFallback, delta)
                                    dragBrightness = next
                                    osdFraction = next
                                    activity?.window?.let { w ->
                                        val lp = w.attributes
                                        lp.screenBrightness = next
                                        w.attributes = lp
                                    }
                                }
                                OsdKind.Volume -> {
                                    val (nextNorm, step) = VideoPlayerHelpers.nextVolume(dragVolumeNorm, maxVolume, delta)
                                    dragVolumeNorm = nextNorm
                                    osdFraction = nextNorm
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                                }
                                null -> Unit
                            }
                        }
                    },
            )
        }

        // Subtitles / Synced Lyrics overlay.
        if (!inPip && displayedCaption.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = if (hudVisible && !locked) 116.dp else 28.dp, start = 24.dp, end = 24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = displayedCaption,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Brightness / Volume vertical glass OSD pill.
        AnimatedVisibility(
            visible = !inPip && osdKind != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (osdKind == OsdKind.Brightness) Alignment.CenterStart else Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .cadenceGlassTint(RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (osdKind == OsdKind.Brightness) Icons.Rounded.Brightness6 else Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
                Box(
                    modifier = Modifier
                        .width(6.dp)
                        .height(110.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(osdFraction.coerceIn(0.02f, 1f))
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
                Text(
                    text = "${(osdFraction * 100).roundToInt()}%",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Double-tap seek feedback pill.
        AnimatedVisibility(
            visible = !inPip && seekFeedback != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Box(
                modifier = Modifier
                    .cadenceGlassTint(CircleShape)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    text = seekFeedback.orEmpty(),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Minimalistic Frosted-Glass HUD.
        AnimatedVisibility(
            visible = !inPip && hudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.65f),
                            0.28f to Color.Transparent,
                            0.72f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.78f),
                        ),
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                if (locked) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 28.dp)
                            .cadenceGlassTint(CircleShape)
                            .clickable {
                                locked = false
                                hudInteractionTick++
                            }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.LockOpen, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.video_unlock), color = Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else {
                    // Top bar
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .size(42.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back), tint = Color.White)
                        }
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = meta.title,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (meta.isExplicit) VideoMetaBadge("E")
                                if (streamResolution.isNotBlank()) VideoMetaBadge(streamResolution)
                            }
                            if (meta.artist.isNotBlank()) {
                                Text(
                                    text = if (meta.year.isNotBlank()) "${meta.artist} · ${meta.year}" else meta.artist,
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = { locked = true; hudInteractionTick++ },
                            modifier = Modifier
                                .size(40.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(Icons.Rounded.Lock, stringResource(R.string.video_lock), tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = onEnterPip,
                            modifier = Modifier
                                .size(40.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(Icons.Rounded.PictureInPictureAlt, stringResource(R.string.video_pip), tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }

                    // Center playback controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        IconButton(
                            onClick = {
                                player?.let { p -> p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L)) }
                                hudInteractionTick++
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(Icons.Rounded.Replay10, "-10s", tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                        IconButton(
                            onClick = {
                                player?.let { p -> if (p.isPlaying) p.pause() else p.play() }
                                hudInteractionTick++
                            },
                            enabled = player != null,
                            modifier = Modifier
                                .size(66.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play),
                                tint = Color.White,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                player?.let { p -> p.seekTo((p.currentPosition + 10_000L).coerceAtMost(p.duration.coerceAtLeast(0L))) }
                                hudInteractionTick++
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .cadenceGlassTint(CircleShape),
                        ) {
                            Icon(Icons.Rounded.Forward10, "+10s", tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                    }

                    // Bottom seek bar + glass control pills
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showSpeedPicker) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .cadenceGlassTint(RoundedCornerShape(20.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                VideoPlayerHelpers.speedOptions.forEach { option ->
                                    val selected = option == speed
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                            .clickable {
                                                speed = option
                                                player?.setPlaybackSpeed(option)
                                                showSpeedPicker = false
                                                hudInteractionTick++
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = VideoPlayerHelpers.formatSpeed(option),
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }

                        if (showQualityPicker) {
                            val dynamicOptions = remember(availableHeights) {
                                VideoPlayerHelpers.availableQualityOptions(availableHeights)
                            }
                            Row(
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .cadenceGlassTint(RoundedCornerShape(20.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                dynamicOptions.forEach { q ->
                                    val selected = q == videoQuality
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                            .clickable {
                                                onQualitySelect(q)
                                                showQualityPicker = false
                                                hudInteractionTick++
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = qualityChipLabel(q, availableHeights.any { it >= 2160 }),
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }

                        val displayPos = if (scrubbing) (scrubFraction * durationMs).toLong() else positionMs
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = formatTime(displayPos),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Slider(
                                value = if (scrubbing) scrubFraction else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                                onValueChange = { f ->
                                    scrubbing = true
                                    scrubFraction = f
                                    hudInteractionTick++
                                },
                                onValueChangeFinished = {
                                    player?.seekTo((scrubFraction * durationMs).toLong())
                                    scrubbing = false
                                    hudInteractionTick++
                                },
                                enabled = player != null && durationMs > 0,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatTime(durationMs),
                                color = Color.White.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (ccOn && syncedLyrics is Lyrics.Synced) {
                                Row(
                                    modifier = Modifier
                                        .cadenceGlassTint(CircleShape)
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        "-0.5s",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { onNudgeLyricsOffset(-500L); hudInteractionTick++ }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                    Text(
                                        if (lyricsOffsetMs == 0L) "Sync" else String.format(java.util.Locale.US, "%+.1fs", lyricsOffsetMs / 1000f),
                                        color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        "+0.5s",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { onNudgeLyricsOffset(500L); hudInteractionTick++ }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            VideoControlPill(
                                icon = if (ccOn) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionOff,
                                label = stringResource(R.string.video_cc_lyrics),
                                active = ccOn && (subtitleText.isNotBlank() || syncedLyrics is Lyrics.Synced),
                                onClick = {
                                    val hasText = player?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT } == true
                                    val hasLyrics = syncedLyrics is Lyrics.Synced
                                    if (!hasText && !hasLyrics) {
                                        Toast.makeText(context, context.getString(R.string.video_no_captions), Toast.LENGTH_SHORT).show()
                                    } else {
                                        ccOn = !ccOn
                                        if (hasText) {
                                            player?.let { p ->
                                                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !ccOn)
                                                    .build()
                                            }
                                        }
                                    }
                                    hudInteractionTick++
                                },
                            )
                            VideoControlPill(
                                icon = Icons.Rounded.Speed,
                                label = VideoPlayerHelpers.formatSpeed(speed),
                                active = speed != 1.0f,
                                onClick = {
                                    showSpeedPicker = !showSpeedPicker
                                    showQualityPicker = false
                                    hudInteractionTick++
                                },
                            )
                            VideoControlPill(
                                icon = Icons.Rounded.HighQuality,
                                label = streamResolution.ifBlank { qualityChipLabel(videoQuality, availableHeights.any { it >= 2160 }) },
                                active = showQualityPicker,
                                onClick = {
                                    showQualityPicker = !showQualityPicker
                                    showSpeedPicker = false
                                    hudInteractionTick++
                                },
                            )
                            VideoControlPill(
                                icon = Icons.Rounded.FitScreen,
                                label = stringResource(if (fillCrop) R.string.video_fill else R.string.video_fit),
                                active = fillCrop,
                                onClick = {
                                    fillCrop = !fillCrop
                                    hudInteractionTick++
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoMetaBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White.copy(alpha = 0.22f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun VideoControlPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .cadenceGlassTint(CircleShape)
            .then(if (active) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f), CircleShape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun qualityChipLabel(q: String, has4K: Boolean = false): String = when (q) {
    "max" -> if (has4K) "4K (${stringResource(R.string.set_video_max)})" else stringResource(R.string.set_video_max)
    "1080" -> "1080p"
    "720" -> "720p"
    else -> stringResource(R.string.set_video_auto)
}
