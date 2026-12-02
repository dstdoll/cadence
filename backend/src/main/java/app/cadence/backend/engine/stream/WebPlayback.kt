package app.cadence.backend.engine.stream

import android.content.Context
import app.cadence.backend.engine.AmpConfig
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.real.SessionStore
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * Web Playback + Widevine resolver for AAC-only tracks that lack `enhancedHls` in the catalogue.
 * Mirrors Apple's web player (`webPlayback` -> `28:ctrp256` HLS -> `acquireWebPlaybackLicense`),
 * letting ExoPlayer's native MediaDrm handle Widevine decryption.
 */
object WebPlayback {
    const val SCHEME = "cadence-web"
    private const val PREFIX = "$SCHEME://track/"
    private const val WEB_PLAYBACK_URL = "https://play.music.apple.com/WebObjects/MZPlay.woa/wa/webPlayback"
    private const val LICENSE_URL = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense"
    private const val FLAVOR_AAC_256 = "28:ctrp256"
    private const val MAX_KEY_CACHE = 64
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36"

    private data class KeyMeta(val keyUri: String, val licenseUrl: String)

    private val keyMetaByTrack = object : LinkedHashMap<String, KeyMeta>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, KeyMeta>): Boolean =
            size > MAX_KEY_CACHE
    }

    fun uriFor(trackId: String): String = PREFIX + trackId

    fun trackIdOf(uri: String): String? =
        uri.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { it.isNotBlank() }

    /** Resolves the `28:ctrp256` Widevine HLS media playlist for [trackId] and returns its UTF-8 bytes. */
    fun resolvePlaylistBytes(context: Context, trackId: String): ByteArray {
        val (devToken, userToken) = tokens(context)
        val body = JSONObject().put("salableAdamId", trackId).toString()
        val resp = postJson(WEB_PLAYBACK_URL, devToken, userToken, body)
        val songList = resp.optJSONArray("songList")
            ?: throw IOException("webPlayback returned no songList for $trackId")
        if (songList.length() == 0) throw IOException("webPlayback songList empty for $trackId")
        val assets = songList.getJSONObject(0).optJSONArray("assets")
            ?: throw IOException("webPlayback returned no assets for $trackId")

        var playlistUrl: String? = null
        var licenseUrl = LICENSE_URL
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val flavor = a.optString("flavor")
            val url = a.optString("URL").takeIf { it.isNotBlank() } ?: continue
            if (flavor == FLAVOR_AAC_256 || playlistUrl == null) {
                playlistUrl = url
                a.optString("license-url").takeIf { it.isNotBlank() }?.let { licenseUrl = it }
                if (flavor == FLAVOR_AAC_256) break
            }
        }
        val m3u8Url = playlistUrl ?: throw IOException("No 28:ctrp256 asset for $trackId")
        CadenceLog.i("webplay", "track=$trackId url=$m3u8Url")

        val rawM3u8 = getText(m3u8Url)
        val keyUri = extractWidevineKeyUri(rawM3u8)
        if (keyUri != null) {
            synchronized(keyMetaByTrack) { keyMetaByTrack[trackId] = KeyMeta(keyUri, licenseUrl) }
        }
        val resolved = absolutizePlaylist(rawM3u8, URL(m3u8Url))
        CadenceLog.i("webplay", "track=$trackId playlist=${resolved.length}B key=${keyUri != null}")
        return resolved.toByteArray(Charsets.UTF_8)
    }

    /** Exchanges a Widevine [challenge] for [trackId] with Apple's web playback license endpoint. */
    fun exchangeLicense(context: Context, trackId: String, challenge: ByteArray): ByteArray {
        val (devToken, userToken) = tokens(context)
        val meta = synchronized(keyMetaByTrack) { keyMetaByTrack[trackId] }
            ?: throw IOException("Missing Widevine key URI for $trackId")
        val reqJson = JSONObject()
            .put("challenge", Base64.getEncoder().encodeToString(challenge))
            .put("key-system", "com.widevine.alpha")
            .put("uri", meta.keyUri)
            .put("adamId", trackId)
            .put("isLibrary", false)
            .put("user-initiated", true)
            .toString()
        val resp = postJson(meta.licenseUrl, devToken, userToken, reqJson)
        val errorCode = resp.optInt("errorCode", 0)
        val status = resp.optInt("status", 0)
        if (errorCode != 0 || status != 0) {
            throw IOException("Widevine license rejected: errorCode=$errorCode status=$status")
        }
        val licenseB64 = resp.optString("license")
        if (licenseB64.isBlank()) throw IOException("Empty Widevine license for $trackId")
        CadenceLog.i("webplay", "track=$trackId Widevine license ok")
        return Base64.getDecoder().decode(licenseB64)
    }

    /** Resolved music video stream metadata for Widevine HLS playback. */
    data class VideoSource(
        val videoId: String,
        val playlistUrl: String,
        val licenseUrl: String,
        val certUrl: String?,
        val keyUri: String,
        val headers: Map<String, String>,
        val playbackMaster: String?,
        val audioKeyUri: String? = null,
        val availableHeights: List<Int> = emptyList(),
    )

    /** Resolves a music video's HLS master playlist, chosen variant, and Widevine key URIs. */
    fun resolveVideo(
        context: Context,
        videoId: String,
        maxHeight: Int = 1080,
        allowHevc: Boolean = true,
        allowHdr: Boolean = false,
        audioOnly: Boolean = false,
    ): VideoSource {
        val (devToken, userToken) = tokens(context)
        val body = JSONObject().put("salableAdamId", videoId).toString()
        val resp = postJson(WEB_PLAYBACK_URL, devToken, userToken, body)
        val song = resp.optJSONArray("songList")?.optJSONObject(0)
            ?: throw IOException("webPlayback returned no songList for video $videoId")
        val masterUrl = song.optString("hls-playlist-url").takeIf { it.isNotBlank() }
            ?: throw IOException("webPlayback returned no HLS playlist for video $videoId")
        val certUrl = song.optString("widevine-cert-url").takeIf { it.isNotBlank() }
            ?: song.optString("hls-key-cert-url").takeIf { it.isNotBlank() }
        val licenseUrl = song.optString("hls-key-server-url").takeIf { it.isNotBlank() } ?: LICENSE_URL
        val rawMaster = getText(masterUrl)
        val variants = if (audioOnly) emptyList() else VideoVariants.parse(rawMaster, masterUrl)
        val chosenVariant = if (audioOnly) null else VideoVariants.choose(variants, maxHeight, allowHevc, allowHdr)
        val chosen = chosenVariant?.url
        val variant = chosen ?: extractFallbackStreamUrl(rawMaster, masterUrl) ?: masterUrl
        val playbackMaster = VideoVariants.playbackMaster(rawMaster, masterUrl, variant)
        val rawVariant = getText(variant)
        val keyUri = extractWidevineKeyUri(rawVariant)
            ?: extractAudioKeyUri(rawMaster, masterUrl)
            ?: throw IOException("No Widevine key in the HLS variant for video $videoId")
        val audioKeyUri = extractAudioKeyUri(playbackMaster, masterUrl) ?: extractAudioKeyUri(rawMaster, masterUrl)
        val headers = mapOf(
            "Origin" to "https://music.apple.com",
            "Referer" to "https://music.apple.com/",
            "User-Agent" to BROWSER_UA,
        )
        val availHeights = variants.map { it.height }.filter { it > 0 }.distinct().sortedDescending()
        val availSummary = variants.joinToString(",") { "${it.width}x${it.height}" }
        CadenceLog.i(
            "video",
            "resolved $videoId cap=${maxHeight}p hevc=$allowHevc hdr=$allowHdr avail=[$availSummary] chosen=${chosenVariant?.width}x${chosenVariant?.height} keyScheme=${keyUri.substringBefore(':')} cert=${certUrl != null} audioKeyDistinct=${audioKeyUri != null && audioKeyUri != keyUri}",
        )
        return VideoSource(videoId, variant, licenseUrl, certUrl, keyUri, headers, playbackMaster, audioKeyUri, availHeights)
    }

    /** Exchanges a Widevine [challenge] for a music video license. */
    fun exchangeVideoLicense(context: Context, source: VideoSource, challenge: ByteArray, keyUri: String = source.keyUri): ByteArray {
        val (devToken, userToken) = tokens(context)
        val reqJson = JSONObject()
            .put("challenge", Base64.getEncoder().encodeToString(challenge))
            .put("key-system", "com.widevine.alpha")
            .put("uri", keyUri)
            .put("adamId", source.videoId)
            .put("isLibrary", false)
            .put("user-initiated", true)
            .toString()
        val resp = postJson(
            source.licenseUrl,
            devToken,
            userToken,
            reqJson,
            mapOf("X-Apple-Music-User-Token" to userToken, "Accept" to "application/json"),
        )
        val errorCode = resp.optInt("errorCode", 0)
        val status = resp.optInt("status", 0)
        if (errorCode != 0 || status != 0) {
            val msg = resp.optString("message").take(160)
            CadenceLog.e("video", "license rejected for ${source.videoId}: errorCode=$errorCode status=$status msg=$msg keyScheme=${keyUri.substringBefore(':')}")
            throw IOException("Widevine video license rejected: errorCode=$errorCode status=$status $msg".trim())
        }
        val license = resp.optString("license")
        if (license.isBlank()) {
            val keys = resp.keys().asSequence().toList().joinToString(",")
            CadenceLog.e("video", "empty license for ${source.videoId}: keys=[$keys] keyScheme=${keyUri.substringBefore(':')}")
            throw IOException("Empty Widevine video license for ${source.videoId} (keys=[$keys])")
        }
        val bytes = Base64.getDecoder().decode(license)
        val head = bytes.take(4).joinToString("") { "%02x".format(it) }
        CadenceLog.i("video", "license ok for ${source.videoId}: ${bytes.size} bytes head=$head renew=${resp.optString("renew-after")}")
        return bytes
    }

    /** Fetches the Widevine server certificate for [source], if advertised. */
    fun videoServerCertificate(source: VideoSource): ByteArray? {
        val url = source.certUrl ?: return null
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Origin", "https://music.apple.com")
                setRequestProperty("Referer", "https://music.apple.com/")
                setRequestProperty("User-Agent", BROWSER_UA)
            }
            try {
                if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun extractFallbackStreamUrl(rawMaster: String, masterUrl: String): String? =
        rawMaster.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?.let { VideoVariants.absoluteMedia(masterUrl, it) }

    private fun extractAudioKeyUri(rawMaster: String, masterUrl: String): String? {
        val uriRegex = Regex("""URI="([^"]+)"""")
        val audioLine = rawMaster.lineSequence()
            .filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") }
            .firstOrNull() ?: return null
        val rel = uriRegex.find(audioLine)?.groupValues?.get(1) ?: return null
        val abs = VideoVariants.absoluteMedia(masterUrl, rel) ?: return null
        return runCatching { extractWidevineKeyUri(getText(abs)) }.getOrNull()
    }

    private fun tokens(context: Context): Pair<String, String> {
        val amp = AmpConfig.load(context) ?: throw IOException("No MusicKit developer token")
        val userToken = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() }
            ?: amp.mediaUserToken
        if (userToken.isBlank()) throw IOException("No media-user-token for web playback")
        return amp.devToken to userToken
    }

    private fun postJson(
        url: String,
        devToken: String,
        userToken: String,
        payload: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $devToken")
            setRequestProperty("media-user-token", userToken)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Origin", "https://music.apple.com")
            setRequestProperty("Referer", "https://music.apple.com/")
            setRequestProperty("User-Agent", BROWSER_UA)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("POST $url -> HTTP $code")
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun getText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Origin", "https://music.apple.com")
            setRequestProperty("Referer", "https://music.apple.com/")
            setRequestProperty("User-Agent", BROWSER_UA)
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("GET $url -> HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** Builds a WidevineCencHeader protobuf (`algorithm = AESCTR`, `key_id = keyId`) for ExoPlayer's HLS parser. */
    internal fun buildWidevineCencPssh(keyId: ByteArray): ByteArray =
        byteArrayOf(0x08, 0x01, 0x12, keyId.size.toByte()) + keyId

    internal fun absolutizePlaylist(m3u8: String, baseUrl: URL): String {
        val uriRegex = Regex("""URI="([^"]+)"""")
        return m3u8.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#EXT-X-MAP:") -> uriRegex.replace(line) { m ->
                    val abs = URL(baseUrl, m.groupValues[1]).toString()
                    """URI="$abs""""
                }
                trimmed.startsWith("#EXT-X-KEY:") && trimmed.contains("METHOD=ISO-23001-7") -> {
                    var rewritten = trimmed.replace(
                        "METHOD=ISO-23001-7",
                        """METHOD=SAMPLE-AES-CENC,KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"""",
                    )
                    val m = uriRegex.find(rewritten)
                    val b64 = m?.groupValues?.get(1).orEmpty().substringAfter("base64,", "")
                    if (b64.isNotBlank() && m != null) {
                        val keyId = Base64.getDecoder().decode(b64)
                        val protoB64 = Base64.getEncoder().encodeToString(buildWidevineCencPssh(keyId))
                        rewritten = rewritten.replaceRange(m.range, """URI="data:text/plain;base64,$protoB64"""")
                    }
                    rewritten
                }
                trimmed.startsWith("#") -> line
                else -> URL(baseUrl, trimmed).toString()
            }
        }
    }

    internal fun extractWidevineKeyUri(m3u8: String): String? {
        val uriRegex = Regex("""URI="([^"]+)"""")
        val keys = m3u8.lineSequence().filter { it.startsWith("#EXT-X-KEY:") }.toList()
        val widevine = keys.firstOrNull { it.contains("edef8ba9", ignoreCase = true) }
            ?: keys.firstOrNull { it.contains("URI=\"data:", ignoreCase = true) }
        return widevine?.let { uriRegex.find(it)?.groupValues?.get(1) }
    }

    @Volatile private var aacDiskCache: AacCache? = null
    private val aacCacheLock = Any()

    /**
     * Process-wide decrypted `.m4a` cache for AAC-only tracks. Cold misses still stream immediately
     * via Widevine HLS; this cache fills in the background for instant replay and queue transitions.
     */
    fun aacCache(context: Context): AacCache = aacDiskCache ?: synchronized(aacCacheLock) {
        val app = context.applicationContext
        aacDiskCache ?: AacCache(
            root = java.io.File(app.cacheDir, "aac-stream"),
            fetcher = AacCache.TrackFetcher { trackId, outFile -> fetchClearM4a(app, trackId, outFile) },
            log = { CadenceLog.i("aac-cache", it) },
        ).also { aacDiskCache = it }
    }

    private fun fetchClearM4a(context: Context, trackId: String, outFile: java.io.File): Boolean {
        if (!app.cadence.backend.engine.media.EngineDownloader.initNative(context)) return false
        val asset = app.cadence.backend.engine.media.NativeWrapper.m4pAsset(trackId) ?: return false
        val m4pTmp = java.io.File(context.cacheDir, "aac_tmp_${trackId}_${System.nanoTime()}.m4p")
        return try {
            val conn = (URL(asset.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            try {
                if (conn.responseCode !in 200..299) return false
                conn.inputStream.use { input ->
                    m4pTmp.outputStream().use { output -> input.copyTo(output) }
                }
            } finally {
                conn.disconnect()
            }
            val rc = app.cadence.backend.engine.media.NativeDrm.decryptM4pWithMeta(
                asset.decryptorCtx,
                m4pTmp.absolutePath,
                outFile.absolutePath,
                "{}",
                null,
                null,
            )
            rc == 0
        } finally {
            m4pTmp.delete()
            app.cadence.backend.engine.media.NativeWrapper.releaseM4pContext(asset.decryptorCtx)
        }
    }
}
