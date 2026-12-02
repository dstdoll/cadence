@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.cadence.feature.nowplaying

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.cadence.LocalContainer
import app.cadence.R
import app.cadence.VideoActivity
import app.cadence.core.design.Artwork
import app.cadence.core.design.rememberHaptic
import app.cadence.core.theme.CadenceGlassSurface
import kotlinx.coroutines.launch

/** Floating frosted-glass pill above the navigation bar for both audio tracks and active music videos. */
@Composable
fun MiniPlayer(
    onExpand: () -> Unit,
    dragModifier: Modifier,
    modifier: Modifier = Modifier,
    showLiveVideoSurface: Boolean = false,
) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val state by c.player.state.collectAsStateWithLifecycle()
    val videoState by c.videoPlayer.state.collectAsStateWithLifecycle()
    val videoExo by c.videoPlayer.playerFlow.collectAsStateWithLifecycle()
    val activeVideo = videoState.activeVideo
    val info = state.current
    if (activeVideo == null && info == null) return

    val clock = rememberPlaybackClock(state.isPlaying, c.player::position)
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()

    val isVideo = activeVideo != null
    val title = activeVideo?.title ?: info!!.track.title
    val artist = activeVideo?.artist ?: info!!.artist.name
    val isPlaying = if (isVideo) videoState.isPlaying else state.isPlaying
    val progress = if (isVideo) videoState.progress else (clock.value.toFloat() / state.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)

    CadenceGlassSurface(
        shape = RoundedCornerShape(28.dp),
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .padding(horizontal = 16.dp)
            .then(dragModifier)
            .clickable(onClick = onExpand)
            .pointerInput(isVideo) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val v = shift.value
                        if (isVideo) {
                            if (v < -120f) { c.videoPlayer.skipBy(10_000L); haptic(HapticFeedbackType.GestureEnd) }
                            if (v > 120f) { c.videoPlayer.skipBy(-10_000L); haptic(HapticFeedbackType.GestureEnd) }
                        } else {
                            if (v < -120f) { c.player.next(); haptic(HapticFeedbackType.GestureEnd) }
                            if (v > 120f) { c.player.previous(); haptic(HapticFeedbackType.GestureEnd) }
                        }
                        scope.launch { shift.animateTo(0f) }
                    },
                ) { change, dx ->
                    change.consume()
                    scope.launch { shift.snapTo(shift.value + dx * 0.6f) }
                }
            },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 5.dp)
                    .graphicsLayer {
                        translationX = shift.value
                        alpha = 1f - (kotlin.math.abs(shift.value) / 600f)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (activeVideo != null) {
                    Box(
                        modifier = Modifier
                            .size(width = 56.dp, height = 36.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    ) {
                        if (showLiveVideoSurface && videoExo != null && !videoState.requiresSecureSurface) {
                            PlayerSurface(
                                player = videoExo!!,
                                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Artwork(
                                key = activeVideo.id,
                                colors = listOf("#1C1C22", "#2C2C34"),
                                modifier = Modifier.fillMaxSize(),
                                shape = RoundedCornerShape(8.dp),
                                coverUrl = activeVideo.artworkUrl,
                            )
                        }
                    }
                } else {
                    Artwork(
                        key = info!!.album.id,
                        colors = info.album.colors,
                        modifier = Modifier.size(40.dp),
                        shape = RoundedCornerShape(8.dp),
                        coverUrl = info.album.cover,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { if (isVideo) c.videoPlayer.togglePlay() else c.player.togglePlay() },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play),
                    )
                }
                if (activeVideo != null) {
                    IconButton(
                        onClick = {
                            context.startActivity(
                                Intent(context, VideoActivity::class.java).apply {
                                    putExtra(VideoActivity.EXTRA_VIDEO_ID, activeVideo.id)
                                },
                            )
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = stringResource(R.string.video_action_fullscreen),
                        )
                    }
                } else {
                    IconButton(
                        onClick = { c.player.next() },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FastForward,
                            contentDescription = stringResource(R.string.cd_next),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.Transparent,
                    drawStopIndicator = {},
                )
            }
        }
    }
}
