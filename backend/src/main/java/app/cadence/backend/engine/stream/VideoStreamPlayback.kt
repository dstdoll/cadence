package app.cadence.backend.engine.stream

import android.content.Context
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.engine.media.EngineDownloader
import app.cadence.backend.engine.media.NativeDrm
import app.cadence.backend.engine.media.NativeWrapper
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * FairPlay-decrypted synthetic HLS (`cadence-video://...`) for music videos, using
 * [NativeWrapper.kdVideo] + [NativeDrm.clearVideoSegment] so ExoPlayer plays clear fMP4
 * segments without needing Widevine L1 secure surfaces.
 */
object VideoStreamPlayback {
    const val SCHEME = "cadence-video"
    private const val PREFIX = "$SCHEME://video/"
    private val streams = ConcurrentHashMap<String, VStream>()
    private val segmentCache = ConcurrentHashMap<String, ByteArray>()
    private const val CACHE_MAX = 8

    fun uriFor(videoId: String): String = "$PREFIX$videoId/master.m3u8"
    fun videoIdOf(uri: String): String? =
        uri.removePrefix(PREFIX).substringBefore('/').takeIf { it.isNotBlank() && uri.startsWith(PREFIX) }

    fun payload(context: Context, uri: String): ByteArray {
        val videoId = videoIdOf(uri) ?: throw java.io.IOException("Not a cadence-video URI: $uri")
        val stream = streams[videoId] ?: resolve(context.applicationContext, videoId).also { streams[videoId] = it }
        val rest = uri.removePrefix("$PREFIX$videoId/")
        return when {
            rest == "master.m3u8" -> stream.master
            rest == "video.m3u8" -> stream.videoPlaylist
            rest == "audio.m3u8" -> stream.audioPlaylist ?: throw java.io.IOException("No audio track")
            rest == "video_init.mp4" -> stream.video.clearInit
            rest == "audio_init.mp4" -> stream.audio?.clearInit ?: throw java.io.IOException("No audio track")
            rest.startsWith("video_seg_") -> segment(stream, stream.video, rest.removePrefix("video_seg_").removeSuffix(".m4s"), "v")
            rest.startsWith("audio_seg_") -> stream.audio?.let {
                segment(stream, it, rest.removePrefix("audio_seg_").removeSuffix(".m4s"), "a")
            } ?: throw java.io.IOException("No audio track")
            else -> throw java.io.IOException("Unknown cadence-video path: $rest")
        }
    }

    private class Track(
        val keyUri: String,
        val kd: Long,
        val keys: List<String>,
        val kds: Map<String, Long>,
        val originalInit: ByteArray,
        val clearInit: ByteArray,
        val segments: List<String>,
        val durations: List<Double>,
        val headers: Map<String, String>,
        val width: Int,
        val height: Int,
    )

    private class VStream(
        val id: String,
        val video: Track,
        val audio: Track?,
        val master: ByteArray,
        val videoPlaylist: ByteArray,
        val audioPlaylist: ByteArray?,
    )

    private fun resolve(context: Context, videoId: String): VStream = runBlocking {
        check(EngineDownloader.initNative(context)) { "Native engine failed to initialise" }
        val caps = VideoCapabilities.of(context)
        val videoSource = WebPlayback.resolveVideo(
            context = context,
            videoId = videoId,
            maxHeight = caps.maxHeight,
            allowHevc = caps.hevc,
            allowHdr = caps.hdr,
            audioOnly = false,
        )
        val video = track(videoId, videoSource.playlistUrl, videoSource.headers, "video")
        val audio = runCatching {
            val a = WebPlayback.resolveVideo(context, videoId, 0, allowHevc = false, allowHdr = false, audioOnly = true)
            track(videoId, a.playlistUrl, a.headers, "audio")
        }.onFailure { CadenceLog.i("video", "fairplay audio track unavailable: ${it.message}") }.getOrNull()
        val master = buildMaster(video, audio, videoId)
        val vpl = mediaPlaylist(video, videoId, "video")
        val apl = audio?.let { mediaPlaylist(it, videoId, "audio") }
        CadenceLog.i("video", "fairplay stream $videoId: ${video.segments.size} video segs, ${audio?.segments?.size ?: 0} audio segs")
        VStream(videoId, video, audio, master, vpl, apl)
    }

    private fun track(videoId: String, playlistUrl: String, headers: Map<String, String>, kind: String): Track {
        val text = get(playlistUrl, headers).toString(Charsets.UTF_8)
        val base = URL(playlistUrl)
        val initRel = Regex("#EXT-X-MAP:URI=\"([^\"]+)\"").find(text)?.groupValues?.get(1)
            ?: throw java.io.IOException("$kind playlist has no EXT-X-MAP")
        val keyUri = Regex("URI=\"(skd://[^\"]+)\"").find(text)?.groupValues?.get(1)
            ?: throw java.io.IOException("$kind playlist has no FairPlay skd URI")
        val segments = ArrayList<String>()
        val durations = ArrayList<Double>()
        val keys = ArrayList<String>()
        var pending: Double? = null
        var currentKey: String? = null
        for (line in text.lineSequence()) {
            if (line.startsWith("#EXT-X-KEY")) {
                currentKey = Regex("URI=\"(skd://[^\"]+)\"").find(line)?.groupValues?.get(1) ?: currentKey
            } else if (line.startsWith("#EXTINF:")) {
                pending = line.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull()
            } else if (line.isNotBlank() && !line.startsWith("#")) {
                val key = currentKey ?: keyUri
                segments += URL(base, line.trim()).toString()
                durations += pending ?: 0.0
                keys += key
                pending = null
            }
        }
        if (segments.isEmpty()) throw java.io.IOException("$kind playlist has no segments")
        val initUrl = URL(base, initRel).toString()
        val originalInit = get(initUrl, headers)
        val kds = keys.distinct().associateWith { u ->
            val h = if (kind == "video") NativeWrapper.kdVideo(videoId, u) else NativeWrapper.kd(videoId, u)
            if (h == 0L) throw java.io.IOException("No FairPlay context for $kind key")
            h
        }
        val kd = kds.getValue(keyUri)
        val clearInit = NativeDrm.clearInit(originalInit)
        val res = Regex("RESOLUTION=(\\d+)x(\\d+)").find(text)
        val width = res?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val height = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
        return Track(keyUri, kd, keys, kds, originalInit, clearInit, segments, durations, headers, width, height)
    }

    private fun segment(stream: VStream, track: Track, index: String, tag: String): ByteArray {
        val i = index.toIntOrNull() ?: throw java.io.IOException("Bad segment index")
        if (i !in track.segments.indices) throw java.io.IOException("Segment $i out of range")
        val key = "${stream.id}:$tag:$i"
        segmentCache[key]?.let { return it }
        val encrypted = get(track.segments[i], track.headers)
        val kd = track.kds[track.keys[i]] ?: track.kd
        val clear = if (tag == "v") {
            NativeDrm.clearVideoSegment(kd, track.originalInit, encrypted)
        } else {
            NativeDrm.clearSegment(kd, track.originalInit, encrypted)
        }
        if (segmentCache.size >= CACHE_MAX) segmentCache.keys.firstOrNull()?.let { segmentCache.remove(it) }
        segmentCache[key] = clear
        return clear
    }

    private fun mediaPlaylist(track: Track, videoId: String, tag: String): ByteArray {
        val target = (track.durations.maxOrNull() ?: 4.0).let { Math.ceil(it).toInt().coerceAtLeast(1) }
        val sb = StringBuilder()
        sb.append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:").append(target).append('\n')
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        sb.append("#EXT-X-MAP:URI=\"$PREFIX$videoId/${tag}_init.mp4\"\n")
        track.durations.forEachIndexed { i, d ->
            sb.append("#EXTINF:").append(String.format(java.util.Locale.US, "%.3f", d)).append(",\n")
            sb.append("$PREFIX$videoId/${tag}_seg_").append(i).append(".m4s\n")
        }
        sb.append("#EXT-X-ENDLIST\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildMaster(video: Track, audio: Track?, videoId: String): ByteArray {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-INDEPENDENT-SEGMENTS\n")
        if (audio != null) {
            sb.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"audio\",DEFAULT=YES,AUTOSELECT=YES,URI=\"$PREFIX$videoId/audio.m3u8\"\n")
        }
        sb.append("#EXT-X-STREAM-INF:BANDWIDTH=8000000")
        if (video.width > 0 && video.height > 0) sb.append(",RESOLUTION=").append(video.width).append('x').append(video.height)
        if (audio != null) sb.append(",AUDIO=\"aud\"")
        sb.append('\n').append("$PREFIX$videoId/video.m3u8\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun get(url: String, headers: Map<String, String>): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            if (conn.responseCode !in 200..299) throw java.io.IOException("GET ${url.substringBefore('?')} -> HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}
