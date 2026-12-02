package app.cadence.feature.video

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cadence.LocalContainer
import app.cadence.R
import app.cadence.backend.api.SearchScope
import app.cadence.backend.model.Lyrics
import app.cadence.backend.model.MusicVideo
import app.cadence.backend.search.HitType
import app.cadence.backend.search.SearchHit
import app.cadence.core.design.Artwork
import app.cadence.core.design.LocalNavigator
import app.cadence.core.design.SaveArtworkDialog
import app.cadence.core.design.formatTime
import app.cadence.state.settings.VideoSubtitleMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Long-press / overflow action sheet for music videos, mirroring [app.cadence.core.design.TrackActionsSheet]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoActionsSheet(
    video: MusicVideo,
    onDismiss: () -> Unit,
    beforeNavigate: () -> Unit = {},
) {
    val context = LocalContext.current
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    var saveArtOpen by remember { mutableStateOf(false) }
    val resolvedAlbumId by produceState<String?>(video.albumId, video.id, video.albumName, video.title, video.artist) {
        if (!video.albumId.isNullOrBlank()) {
            value = video.albumId
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                c.videos.get(video.id)?.albumId?.takeIf { it.isNotBlank() }?.let { return@runCatching it }
                val res = c.backend.search.search("${video.title} ${video.artist}".trim(), SearchScope(null))
                val songAlbum = (res.byType[HitType.Song]?.firstOrNull() as? SearchHit.SongHit)?.track?.album?.id
                if (!songAlbum.isNullOrBlank()) return@runCatching songAlbum
                if (video.albumName.isNotBlank()) {
                    val alb = c.backend.search.search("${video.albumName} ${video.artist}".trim(), SearchScope(null))
                    (alb.byType[HitType.Album]?.firstOrNull() as? SearchHit.AlbumHit)?.album?.id
                } else null
            }.getOrNull()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(
                    key = video.id,
                    colors = listOf("#1C1C22", "#2C2C34"),
                    modifier = Modifier
                        .width(88.dp)
                        .aspectRatio(16f / 9f),
                    shape = RoundedCornerShape(10.dp),
                    coverUrl = video.artworkUrl,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = video.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = video.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaLine = listOfNotNull(
                        if (video.isExplicit) "E" else null,
                        if (video.durationMs > 0L) formatTime(video.durationMs) else null,
                    ).joinToString(" · ")
                    if (metaLine.isNotBlank()) {
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            VideoActionRow(Icons.Rounded.PlayArrow, stringResource(R.string.video_action_play)) {
                c.videoPlayer.play(video)
                onDismiss()
            }
            VideoActionRow(Icons.Rounded.Fullscreen, stringResource(R.string.video_action_fullscreen)) {
                onDismiss()
                openMusicVideo(context, video)
            }
            if (!video.previewUrl.isNullOrBlank()) {
                VideoActionRow(Icons.Rounded.Download, stringResource(R.string.video_action_download_preview)) {
                    onDismiss()
                    val s = c.settings.state.value
                    scope.launch {
                        val lyrics = withContext(Dispatchers.IO) {
                            runCatching {
                                val res = c.backend.search.search("${video.title} ${video.artist}".trim(), SearchScope(null))
                                val track = (res.byType[HitType.Song]?.firstOrNull() as? SearchHit.SongHit)?.track
                                if (track != null) c.repository.lyrics(track) else Lyrics.None
                            }.getOrDefault(Lyrics.None)
                        }
                        val saveSub = s.videoSubtitleMode == VideoSubtitleMode.External || s.videoSubtitleMode == VideoSubtitleMode.Both
                        val result = c.videos.savePreview(video, s.videoTreeUri, lyrics, saveSub, s.videoSubtitleFormat)
                        result.onSuccess { path ->
                            Toast.makeText(context, context.getString(R.string.video_saved_to, path), Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(context, err.message ?: "Download failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            VideoActionRow(Icons.Rounded.MusicNote, stringResource(R.string.video_action_play_audio)) {
                onDismiss()
                scope.launch {
                    val track = withContext(Dispatchers.IO) {
                        val res = c.backend.search.search("${video.title} ${video.artist}".trim(), SearchScope(null))
                        (res.byType[HitType.Song]?.firstOrNull() as? SearchHit.SongHit)?.track
                    }
                    if (track != null) {
                        c.player.play(listOf(track), 0, contextTitle = video.title)
                    } else {
                        Toast.makeText(context, context.getString(R.string.video_no_matching_audio), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (video.artist.isNotBlank()) {
                VideoActionRow(Icons.Rounded.Person, stringResource(R.string.video_action_go_artist)) {
                    onDismiss()
                    scope.launch {
                        val artistId = withContext(Dispatchers.IO) {
                            val res = c.backend.search.search(video.artist, SearchScope(null))
                            (res.byType[HitType.Artist]?.firstOrNull() as? SearchHit.ArtistHit)?.artist?.id
                        }
                        if (artistId != null) {
                            beforeNavigate()
                            nav.artist(artistId)
                        }
                    }
                }
            }
            if (!resolvedAlbumId.isNullOrBlank() || video.albumName.isNotBlank()) {
                VideoActionRow(Icons.Rounded.Album, stringResource(R.string.video_action_go_album)) {
                    onDismiss()
                    val directId = resolvedAlbumId
                    if (!directId.isNullOrBlank()) {
                        beforeNavigate()
                        nav.album(directId)
                    } else {
                        scope.launch {
                            val albumId = withContext(Dispatchers.IO) {
                                val res = c.backend.search.search("${video.albumName} ${video.artist}".trim(), SearchScope(null))
                                (res.byType[HitType.Album]?.firstOrNull() as? SearchHit.AlbumHit)?.album?.id
                            }
                            if (albumId != null) {
                                beforeNavigate()
                                nav.album(albumId)
                            }
                        }
                    }
                }
            }
            if (!video.artworkUrl.isNullOrBlank()) {
                VideoActionRow(Icons.Rounded.Image, stringResource(R.string.video_action_save_art)) {
                    saveArtOpen = true
                }
            }
            if (!video.pageUrl.isNullOrBlank()) {
                VideoActionRow(Icons.Rounded.Share, stringResource(R.string.video_action_share)) {
                    onDismiss()
                    val text = "${video.title} · ${video.artist}\n${video.pageUrl}"
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                            null,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (saveArtOpen) {
        SaveArtworkDialog(
            title = video.title,
            itemId = video.id,
            coverUrl = video.artworkUrl,
            motionUrl = null,
            onDismiss = { saveArtOpen = false },
        )
    }
}

@Composable
private fun VideoActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(icon, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
