package app.cadence.feature.video

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cadence.LocalContainer
import app.cadence.R
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.model.MusicVideo
import app.cadence.backend.model.VideoPage
import app.cadence.core.design.Artwork
import app.cadence.core.design.ListScaffold
import app.cadence.core.design.LocalBottomInset
import app.cadence.core.design.SectionHeader
import app.cadence.core.design.formatTime
import app.cadence.core.design.rememberHaptic
import app.cadence.container

/** Starts unified playback in [app.cadence.AppContainer.videoPlayer] and opens [app.cadence.VideoActivity]. */
fun openMusicVideo(context: Context, video: MusicVideo) {
    CadenceLog.i("video", "open ${video.id} '${video.title}' has4K=${video.has4K} hasHDR=${video.hasHDR}")
    (context.applicationContext as? app.cadence.CadenceApp)?.container?.videoPlayer?.play(video)
    val intent = android.content.Intent(context, app.cadence.VideoActivity::class.java).apply {
        putExtra(app.cadence.VideoActivity.EXTRA_VIDEO_ID, video.id)
        putExtra(app.cadence.VideoActivity.EXTRA_TITLE, video.title)
        putExtra(app.cadence.VideoActivity.EXTRA_ARTIST, video.artist)
        putExtra(app.cadence.VideoActivity.EXTRA_YEAR, video.year?.toString().orEmpty())
        putExtra(app.cadence.VideoActivity.EXTRA_DURATION_MS, video.durationMs)
        putExtra(app.cadence.VideoActivity.EXTRA_IS_EXPLICIT, video.isExplicit)
        putExtra(app.cadence.VideoActivity.EXTRA_HAS_4K, video.has4K)
        putExtra(app.cadence.VideoActivity.EXTRA_HAS_HDR, video.hasHDR)
        putExtra(app.cadence.VideoActivity.EXTRA_ARTWORK_URL, video.artworkUrl)
        putExtra(app.cadence.VideoActivity.EXTRA_PREVIEW_URL, video.previewUrl)
        putExtra(app.cadence.VideoActivity.EXTRA_PAGE_URL, video.pageUrl)
    }
    context.startActivity(intent)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoCard(
    video: MusicVideo,
    onClick: (MusicVideo) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 220.dp,
) {
    val haptic = rememberHaptic()
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier
            .width(width)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = { onClick(video) },
                onLongClick = {
                    haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    menuOpen = true
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp)),
        ) {
            Artwork(
                key = video.id,
                colors = listOf("#1C1C22", "#2C2C34"),
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(14.dp),
                coverUrl = video.artworkUrl,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.45f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.55f),
                        ),
                    ),
            )
            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = CircleShape,
                modifier = Modifier.align(Alignment.Center).size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            if (video.durationMs > 0L) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                ) {
                    Text(
                        formatTime(video.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                video.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (video.isExplicit) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(4.dp),
                ) {
                    Text(
                        "E",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Text(
            video.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (menuOpen) {
        VideoActionsSheet(video = video, onDismiss = { menuOpen = false })
    }
}

@Composable
fun VideoShelfHeader(
    title: String,
    onSeeAll: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { SectionHeader(title) }
        if (onSeeAll != null) {
            TextButton(onClick = onSeeAll) { Text(stringResource(R.string.video_see_all)) }
        }
    }
}

@Composable
fun VideoRow(
    videos: List<MusicVideo>,
    onClick: (MusicVideo) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(videos, key = { it.id }) { video ->
            VideoCard(video = video, onClick = onClick)
        }
    }
}

@Composable
fun SeeAllVideosScreen(
    kind: String,
    arg: String,
    title: String,
) {
    val c = LocalContainer.current
    val ctx = LocalContext.current
    var videos by remember(kind, arg) { mutableStateOf<List<MusicVideo>>(emptyList()) }
    var nextOffset by remember(kind, arg) { mutableIntStateOf(0) }
    var hasMore by remember(kind, arg) { mutableStateOf(true) }
    var loading by remember(kind, arg) { mutableStateOf(false) }
    var error by remember(kind, arg) { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }

    suspend fun loadPage(offset: Int): VideoPage = when (kind) {
        "artist" -> c.videos.artistVideos(arg, title, limit = 25, offset = offset)
        "search" -> c.videos.search(arg, limit = 25, offset = offset)
        else -> c.videos.charts(limit = 25, offset = offset)
    }

    LaunchedEffect(kind, arg, retryTick) {
        if (loading) return@LaunchedEffect
        loading = true
        error = null
        val page = loadPage(nextOffset)
        if (page.isFailure) {
            error = page.error
        } else {
            val seen = videos.map { it.id }.toSet()
            videos = videos + page.videos.filter { it.id !in seen }
            nextOffset = page.nextOffset
            hasMore = page.hasMore
        }
        loading = false
    }

    ListScaffold(
        title = title.ifBlank { stringResource(R.string.video_music_videos) },
        showBack = true,
        showSettings = false,
        largeTitle = false,
    ) {
        when {
            videos.isEmpty() && loading -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            videos.isEmpty() && error != null -> item(key = "error") {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { retryTick++ }) { Text(stringResource(R.string.video_retry)) }
                }
            }
            videos.isEmpty() -> item(key = "empty") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.video_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> item(key = "grid") {
                val rows = videos.chunked(2)
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    rows.forEachIndexed { rIdx, pair ->
                        if (rIdx >= rows.lastIndex - 1 && hasMore && !loading) {
                            LaunchedEffect(nextOffset) { retryTick++ }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            pair.forEach { video ->
                                VideoCard(
                                    video = video,
                                    onClick = { openMusicVideo(ctx, it) },
                                    modifier = Modifier.weight(1f),
                                    width = 240.dp,
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
