@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.cadence.playback

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.cadence.backend.api.SearchScope
import app.cadence.backend.api.SearchService
import app.cadence.backend.api.MusicRepository
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.engine.stream.HdrMode
import app.cadence.backend.engine.stream.VideoCapabilities
import app.cadence.backend.engine.stream.VideoVariants
import app.cadence.backend.engine.stream.WebPlayback
import app.cadence.backend.model.Lyrics
import app.cadence.backend.model.MusicVideo
import app.cadence.backend.search.HitType
import app.cadence.backend.search.SearchHit
import app.cadence.state.JsonStore
import app.cadence.state.settings.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class VideoSurfaceOwner { None, MiniPlayer, NowPlaying, Fullscreen }

fun resolveVideoSurfaceOwner(
    fullscreenActive: Boolean,
    nowPlayingExpanded: Boolean,
    hasActiveVideo: Boolean,
): VideoSurfaceOwner = when {
    !hasActiveVideo -> VideoSurfaceOwner.None
    fullscreenActive -> VideoSurfaceOwner.Fullscreen
    nowPlayingExpanded -> VideoSurfaceOwner.NowPlaying
    else -> VideoSurfaceOwner.MiniPlayer
}

data class VideoSessionState(
    val activeVideo: MusicVideo? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val aspectRatio: Float = 16f / 9f,
    val resolutionLabel: String = "",
    val audioFormatLabel: String = "",
    val availableHeights: List<Int> = emptyList(),
    val subtitleText: String = "",
    val syncedLyrics: Lyrics = Lyrics.None,
    val lyricsOffsetMs: Long = 0L,
    val speed: Float = 1.0f,
    val captionsEnabled: Boolean = true,
    val requiresSecureSurface: Boolean = false,
    val ambientTopArgb: Int = 0xFF121216.toInt(),
    val ambientBottomArgb: Int = 0xFF121216.toInt(),
    val error: String? = null,
    val usingPreview: Boolean = false,
) {
    val isActive: Boolean get() = activeVideo != null
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    fun cleared(): VideoSessionState = VideoSessionState()
}

/**
 * Shared video playback engine owned by [app.cadence.AppContainer] so MiniPlayer, NowPlaying,
 * and fullscreen [app.cadence.VideoActivity] seamlessly share a single [ExoPlayer] instance.
 */
class VideoPlaybackManager(
    private val context: Context,
    private val search: SearchService,
    private val repository: MusicRepository,
    private val settings: JsonStore<UserSettings>,
    private val scope: CoroutineScope,
    private val onPauseAudio: () -> Unit,
) {
    private val _state = MutableStateFlow(VideoSessionState())
    val state: StateFlow<VideoSessionState> = _state.asStateFlow()

    private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
    val playerFlow: StateFlow<ExoPlayer?> = _playerFlow.asStateFlow()

    private val _fullscreenActive = MutableStateFlow(false)
    val fullscreenActive: StateFlow<Boolean> = _fullscreenActive.asStateFlow()

    private var loadJob: Job? = null
    private var pollJob: Job? = null
    private var lyricsJob: Job? = null

    fun setFullscreenActive(active: Boolean) {
        _fullscreenActive.value = active
    }

    fun play(video: MusicVideo) {
        if (_state.value.activeVideo?.id == video.id && _playerFlow.value != null && _state.value.error == null) {
            onPauseAudio()
            _playerFlow.value?.play()
            return
        }
        onPauseAudio()
        releasePlayer()
        _state.value = VideoSessionState(activeVideo = video, buffering = true)
        loadLyrics(video)
        startResolution(video, resumeMs = 0L, usePreview = false)
    }

    fun playPreviewFallback() {
        val video = _state.value.activeVideo ?: return
        if (video.previewUrl.isNullOrBlank()) return
        releasePlayer()
        _state.value = _state.value.copy(buffering = true, error = null, usingPreview = true)
        startResolution(video, resumeMs = 0L, usePreview = true)
    }

    fun setQuality(quality: String) {
        val video = _state.value.activeVideo ?: return
        settings.update { it.copy(videoQuality = quality) }
        val resumeMs = (_playerFlow.value?.currentPosition ?: _state.value.positionMs).coerceAtLeast(0L)
        releasePlayer()
        _state.value = _state.value.copy(buffering = true, error = null)
        startResolution(video, resumeMs = resumeMs, usePreview = false)
    }

    fun togglePlay() {
        val p = _playerFlow.value ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            onPauseAudio()
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
            p.play()
        }
    }

    fun pause() {
        _playerFlow.value?.pause()
    }

    fun seekTo(ms: Long) {
        val p = _playerFlow.value ?: return
        val clamped = ms.coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(clamped)
        _state.value = _state.value.copy(positionMs = clamped)
    }

    fun skipBy(deltaMs: Long) {
        val p = _playerFlow.value ?: return
        seekTo(p.currentPosition + deltaMs)
    }

    fun setSpeed(speed: Float) {
        _playerFlow.value?.setPlaybackSpeed(speed)
        _state.value = _state.value.copy(speed = speed)
    }

    fun setVolume(volume: Float) {
        _playerFlow.value?.volume = volume.coerceIn(0f, 1f)
    }

    fun setCaptionsEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(captionsEnabled = enabled)
        _playerFlow.value?.let { p ->
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
                .build()
        }
    }

    fun hasEmbeddedTextTrack(): Boolean =
        _playerFlow.value?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT } == true

    fun updateAmbient(topArgb: Int, bottomArgb: Int) {
        _state.value = _state.value.copy(ambientTopArgb = topArgb, ambientBottomArgb = bottomArgb)
    }

    fun nudgeLyricsOffset(deltaMs: Long) {
        _state.value = _state.value.copy(lyricsOffsetMs = (_state.value.lyricsOffsetMs + deltaMs).coerceIn(-60_000L, 60_000L))
    }

    fun position(): Long = _playerFlow.value?.currentPosition?.coerceAtLeast(0L) ?: _state.value.positionMs

    fun stop() {
        loadJob?.cancel()
        lyricsJob?.cancel()
        releasePlayer()
        _fullscreenActive.value = false
        _state.value = VideoSessionState()
    }

    private fun loadLyrics(video: MusicVideo) {
        lyricsJob?.cancel()
        lyricsJob = scope.launch {
            if (video.title.isBlank()) return@launch
            val cleanTitle = app.cadence.feature.video.VideoPlayerHelpers.cleanVideoTitle(video.title)
            val lyrics = withContext(Dispatchers.IO) {
                runCatching {
                    val query = "$cleanTitle ${video.artist}".trim()
                    val res = search.search(query, SearchScope(null))
                    val candidates = res.byType[HitType.Song].orEmpty().mapNotNull { (it as? SearchHit.SongHit)?.track }
                    val match = candidates
                        .sortedWith(
                            compareByDescending<app.cadence.backend.model.TrackInfo> {
                                it.track.title.equals(cleanTitle, ignoreCase = true)
                            }.thenByDescending {
                                it.artist.name.equals(video.artist, ignoreCase = true)
                            }.thenBy {
                                if (video.durationMs > 0L) kotlin.math.abs(it.track.durationMs - video.durationMs) else 0L
                            },
                        )
                        .firstOrNull()
                    if (match != null) repository.lyrics(match) else Lyrics.None
                }.getOrDefault(Lyrics.None)
            }
            _state.value = _state.value.copy(syncedLyrics = lyrics)
        }
    }

    private fun startResolution(video: MusicVideo, resumeMs: Long, usePreview: Boolean) {
        loadJob?.cancel()
        loadJob = scope.launch {
            if (usePreview) {
                val url = video.previewUrl.orEmpty()
                if (url.isBlank()) {
                    _state.value = _state.value.copy(buffering = false, error = "Preview unavailable")
                    return@launch
                }
                val exo = createPreviewPlayer(url)
                exo.playWhenReady = true
                _playerFlow.value = exo
                startPolling(exo)
                return@launch
            }
            val s = settings.state.value
            val resolved = runCatching {
                withContext(Dispatchers.IO) {
                    HdrMode.mode = s.videoHdr
                    val caps = VideoCapabilities.of(context)
                    val limit = when (s.videoQuality) {
                        "max" -> minOf(4320, caps.maxHeight)
                        "1080" -> minOf(1080, caps.maxHeight)
                        "720" -> minOf(720, caps.maxHeight)
                        else -> caps.maxHeight
                    }
                    WebPlayback.resolveVideo(context, video.id, limit, audioOnly = false, allowHevc = caps.hevc, allowHdr = caps.hdr)
                }
            }.onFailure {
                val msg = it.message ?: it.javaClass.simpleName
                CadenceLog.e("video", "widevine resolve ${video.id} failed ($msg), trying FairPlay native stream")
                val fpExo = runCatching { createFairPlayPlayer(video.id, resumeMs) }.getOrNull()
                if (fpExo != null) {
                    _playerFlow.value = fpExo
                    startPolling(fpExo)
                    return@launch
                }
                _state.value = _state.value.copy(buffering = false, error = msg)
            }.getOrNull() ?: return@launch

            val cert = withContext(Dispatchers.IO) { runCatching { WebPlayback.videoServerCertificate(resolved) }.getOrNull() }
            val kids = withContext(Dispatchers.IO) { runCatching { resolveInitKids(resolved) }.getOrDefault(emptyMap()) }
            _state.value = _state.value.copy(availableHeights = resolved.availableHeights)
            CadenceLog.i("video", "setup ${resolved.videoId}: cert=${cert?.size ?: 0}B kids=${kids.size}")
            val exo = runCatching { createDrmPlayer(resolved, cert, kids) }
                .onFailure {
                    val msg = it.message ?: it.javaClass.simpleName
                    CadenceLog.e("video", "player ${resolved.videoId} setup failed: $msg")
                    _state.value = _state.value.copy(buffering = false, error = msg)
                }.getOrNull() ?: return@launch

            if (resumeMs > 0L) exo.seekTo(resumeMs)
            exo.setPlaybackSpeed(_state.value.speed)
            exo.playWhenReady = true
            _playerFlow.value = exo
            startPolling(exo)
        }
    }

    private fun startPolling(exo: ExoPlayer) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (_playerFlow.value === exo) {
                _state.value = _state.value.copy(
                    isPlaying = exo.isPlaying,
                    buffering = exo.playbackState == Player.STATE_BUFFERING,
                    positionMs = exo.currentPosition.coerceAtLeast(0L),
                    durationMs = exo.duration.takeIf { it > 0L } ?: _state.value.activeVideo?.durationMs ?: 0L,
                )
                delay(350)
            }
        }
    }

    private fun releasePlayer() {
        pollJob?.cancel()
        pollJob = null
        _playerFlow.value?.release()
        _playerFlow.value = null
    }

    private fun createFairPlayPlayer(videoId: String, resumeMs: Long): ExoPlayer {
        val exo = ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        exo.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                _state.value = _state.value.copy(
                    subtitleText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n"),
                )
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    _state.value = _state.value.copy(
                        aspectRatio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height,
                    )
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                val videoFormat = tracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.mediaTrackGroup.getFormat(it) } }
                if (videoFormat != null && videoFormat.height > 0) {
                    val base = if (videoFormat.width >= 3840 || videoFormat.height >= 2160) "4K (${videoFormat.height}p)" else "${videoFormat.height}p"
                    _state.value = _state.value.copy(resolutionLabel = "$base · FairPlay")
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                val detail = "${error.errorCodeName}: ${error.cause?.message ?: error.message ?: "unknown"}"
                CadenceLog.e("video", "fairplay playback $videoId: $detail")
                _state.value = _state.value.copy(buffering = false, error = detail)
            }
        })
        val source = HlsMediaSource.Factory(VideoStreamDataSourceFactory(context))
            .createMediaSource(MediaItem.fromUri(Uri.parse(app.cadence.backend.engine.stream.VideoStreamPlayback.uriFor(videoId))))
        exo.setMediaSource(source)
        exo.prepare()
        if (resumeMs > 0L) exo.seekTo(resumeMs)
        exo.setPlaybackSpeed(_state.value.speed)
        exo.playWhenReady = true
        return exo
    }

    private fun createPreviewPlayer(previewUrl: String): ExoPlayer {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val ds = DefaultDataSource.Factory(context, http)
        val exo = ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        exo.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                _state.value = _state.value.copy(
                    subtitleText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n"),
                )
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    _state.value = _state.value.copy(
                        aspectRatio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height,
                    )
                }
            }
        })
        val source = if (previewUrl.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(Uri.parse(previewUrl)))
        } else {
            ProgressiveMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(Uri.parse(previewUrl)))
        }
        exo.setMediaSource(source)
        exo.prepare()
        return exo
    }

    private fun createDrmPlayer(
        source: WebPlayback.VideoSource,
        serverCertificate: ByteArray?,
        kidsByUrl: Map<String, ByteArray>,
    ): ExoPlayer {
        val uriByChallenge = ConcurrentHashMap<String, String>()
        val callback = object : MediaDrmCallback {
            override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): MediaDrmCallback.Response {
                val url = request.defaultUrl + "&signedRequest=" + String(request.data, Charsets.UTF_8)
                val bytes = URL(url).openStream().use { it.readBytes() }
                return MediaDrmCallback.Response.Builder(bytes).build()
            }

            override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
                val uri = uriByChallenge.remove(Base64.encodeToString(request.data, Base64.NO_WRAP)) ?: source.keyUri.orEmpty()
                val bytes = WebPlayback.exchangeVideoLicense(context, source, request.data, uri)
                return MediaDrmCallback.Response.Builder(bytes).build()
            }
        }
        val provider = ExoMediaDrm.Provider { uuid ->
            val inner = FrameworkMediaDrm.newInstance(uuid)
            if (serverCertificate != null) {
                runCatching {
                    val field = inner.javaClass.getDeclaredField("mediaDrm").apply { isAccessible = true }
                    val mediaDrm = field.get(inner) as android.media.MediaDrm
                    runCatching {
                        mediaDrm.javaClass.getMethod("setServerCertificate", ByteArray::class.java).invoke(mediaDrm, serverCertificate)
                    }.recoverCatching {
                        mediaDrm.javaClass.getMethod("setPropertyByteArray", String::class.java, ByteArray::class.java)
                            .invoke(mediaDrm, "serviceCertificate", serverCertificate)
                    }
                }
            }
            object : ExoMediaDrm by inner {
                override fun getKeyRequest(
                    scope: ByteArray,
                    schemeDatas: MutableList<androidx.media3.common.DrmInitData.SchemeData>?,
                    keyType: Int,
                    optionalParameters: HashMap<String, String>?,
                ): ExoMediaDrm.KeyRequest {
                    val uri = VideoVariants.selectKeyUri(
                        schemeDatas.orEmpty().mapNotNull { it.data },
                        source.keyUri.orEmpty(),
                        source.audioKeyUri,
                    )
                    val req = inner.getKeyRequest(scope, schemeDatas, keyType, optionalParameters)
                    uriByChallenge[Base64.encodeToString(req.data, Base64.NO_WRAP)] = uri
                    return req
                }

                override fun provideKeyResponse(sessionId: ByteArray, response: ByteArray): ByteArray {
                    val out = inner.provideKeyResponse(sessionId, response)
                    val secure = runCatching { inner.requiresSecureDecoder(sessionId, "video/avc") }.getOrDefault(false)
                    _state.value = _state.value.copy(requiresSecureSurface = secure)
                    return out ?: ByteArray(0)
                }
            }
        }
        val drm = DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, provider)
            .setMultiSession(true)
            .build(callback)
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(source.headers).setAllowCrossProtocolRedirects(true)
        val masterUri = "cadence-hls://${source.videoId}/master.m3u8"
        val playbackMaster = source.playbackMaster.orEmpty()
        val playlistUrl = source.playlistUrl.orEmpty()
        val playUri = if (playbackMaster.isNotBlank()) masterUri else playlistUrl
        val defaultKid = kidsByUrl.values.firstOrNull() ?: ByteArray(0)
        val dataSource = if (playbackMaster.isNotBlank() || defaultKid.isNotEmpty()) {
            initKidFactory(
                source.headers,
                defaultKid,
                masterUri = if (playbackMaster.isNotBlank()) masterUri else null,
                masterBody = playbackMaster.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8),
                kidsByUrl = kidsByUrl,
            )
        } else {
            DefaultDataSource.Factory(context, http)
        }
        val mediaSource = HlsMediaSource.Factory(dataSource)
            .setDrmSessionManagerProvider { drm }
            .createMediaSource(MediaItem.fromUri(Uri.parse(playUri)))
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                _state.value = _state.value.copy(
                    subtitleText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n"),
                )
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    _state.value = _state.value.copy(
                        aspectRatio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height,
                    )
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                val videoFormat = tracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.mediaTrackGroup.getFormat(it) } }
                val resLabel = if (videoFormat != null && videoFormat.height > 0) {
                    val base = if (videoFormat.width >= 3840 || videoFormat.height >= 2160) {
                        "4K (${videoFormat.height}p)"
                    } else {
                        "${videoFormat.height}p"
                    }
                    val isHdr = videoFormat.colorInfo?.let { ColorInfo.isTransferHdr(it) } == true
                    if (isHdr) "$base · HDR" else base
                } else {
                    _state.value.resolutionLabel
                }
                val audioFormat = tracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                    ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.mediaTrackGroup.getFormat(it) } }
                val audioLabel = if (audioFormat != null) {
                    val codec = when (audioFormat.sampleMimeType) {
                        "audio/mp4a-latm" -> "AAC"
                        "audio/eac3", "audio/eac3-joc" -> "Atmos"
                        "audio/ac3" -> "AC-3"
                        "audio/alac" -> "ALAC"
                        else -> audioFormat.sampleMimeType?.substringAfter('/')?.uppercase() ?: "Audio"
                    }
                    val kbps = if (audioFormat.bitrate > 0) " ${audioFormat.bitrate / 1000} kbps" else ""
                    val khz = if (audioFormat.sampleRate > 0) " · ${audioFormat.sampleRate / 1000} kHz" else ""
                    "$codec$kbps$khz"
                } else {
                    _state.value.audioFormatLabel
                }
                _state.value = _state.value.copy(resolutionLabel = resLabel, audioFormatLabel = audioLabel)
            }

            var keptVideo = false
            override fun onPlayerError(error: PlaybackException) {
                val detail = "${error.errorCodeName}: ${error.cause?.message ?: error.message ?: "unknown"}"
                CadenceLog.e("video", "playback ${source.videoId}: $detail")
                if (!keptVideo && playbackMaster.isNotBlank() && playlistUrl.isNotBlank()) {
                    keptVideo = true
                    CadenceLog.i("video", "retrying video-only for ${source.videoId}")
                    val videoOnly = HlsMediaSource.Factory(initKidFactory(source.headers, defaultKid, kidsByUrl = kidsByUrl))
                        .setDrmSessionManagerProvider { drm }
                        .createMediaSource(MediaItem.fromUri(Uri.parse(playlistUrl)))
                    player.setMediaSource(videoOnly)
                    player.prepare()
                    player.playWhenReady = true
                } else {
                    _state.value = _state.value.copy(buffering = false, error = detail)
                }
            }
        })
        player.setMediaSource(mediaSource)
        player.prepare()
        return player
    }

    private fun resolveInitKids(source: WebPlayback.VideoSource): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        fun harvest(playlistUrl: String) {
            if (playlistUrl.isBlank()) return
            resolveInitKid(source.copy(playlistUrl = playlistUrl))?.let { (url, kid) ->
                out[url] = kid
                out[url.substringBefore('?')] = kid
            }
        }
        harvest(source.playlistUrl.orEmpty())
        val playbackMaster = source.playbackMaster.orEmpty()
        if (playbackMaster.isNotBlank()) {
            val uriRegex = Regex("""URI="([^"]+)"""")
            playbackMaster.lineSequence()
                .filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") }
                .mapNotNull { uriRegex.find(it)?.groupValues?.get(1) }
                .filter { it.startsWith("http") }
                .forEach { url -> runCatching { harvest(url) } }
        }
        return out
    }

    private fun resolveInitKid(source: WebPlayback.VideoSource): Pair<String, ByteArray>? {
        val playlistUrl = source.playlistUrl ?: return null
        val conn = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            source.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val text = try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val map = Regex("#EXT-X-MAP:URI=\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: return null
        val initUrl = URL(URL(playlistUrl), map).toString()
        val data = text.lineSequence().firstOrNull {
            it.contains("urn:uuid:edef8ba9", true) && it.contains("URI=\"data:", true)
        }?.let { Regex("URI=\"data:[^,]+,([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: return null
        val pssh = Base64.decode(data, Base64.DEFAULT)
        val kid = psshContentId(pssh) ?: return null
        return initUrl to kid
    }

    private fun psshContentId(pssh: ByteArray): ByteArray? {
        val i = (0..pssh.size - 4).firstOrNull {
            pssh[it] == 'p'.code.toByte() && pssh[it + 1] == 's'.code.toByte() &&
                pssh[it + 2] == 's'.code.toByte() && pssh[it + 3] == 'h'.code.toByte()
        } ?: return null
        val body = i + 4
        if (body + 4 + 16 + 4 > pssh.size) return null
        val dataLen = ((pssh[body + 20].toInt() and 0xff) shl 24) or
            ((pssh[body + 21].toInt() and 0xff) shl 16) or
            ((pssh[body + 22].toInt() and 0xff) shl 8) or
            (pssh[body + 23].toInt() and 0xff)
        val dataAt = body + 24
        if (dataAt + dataLen > pssh.size) return null
        var at = dataAt
        val end = dataAt + dataLen
        fun varint(): Long? {
            var v = 0L
            var sh = 0
            while (at < end) {
                val c = pssh[at++].toInt() and 0xff
                v = v or ((c and 0x7f).toLong() shl sh)
                if (c and 0x80 == 0) return v
                sh += 7
            }
            return null
        }
        while (at < end) {
            val key = varint() ?: return null
            val wire = (key and 7).toInt()
            val field = (key shr 3).toInt()
            if (wire == 2) {
                val len = varint()?.toInt() ?: return null
                if (len < 0 || at + len > end) return null
                if ((field == 1 || field == 2) && len == 16) return pssh.copyOfRange(at, at + 16)
                at += len
            } else if (wire == 0) {
                varint() ?: return null
            } else if (wire == 5) {
                at += 4
            } else {
                return null
            }
        }
        return null
    }
}
