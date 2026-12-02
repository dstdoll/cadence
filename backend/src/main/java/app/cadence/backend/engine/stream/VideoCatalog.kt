package app.cadence.backend.engine.stream

import android.content.Context
import app.cadence.backend.engine.AmpConfig
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.model.MusicVideo
import app.cadence.backend.model.VideoPage
import app.cadence.backend.real.SessionStore
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Storefront catalog queries for music videos (search, charts, artist, album, and single lookup). */
object VideoCatalog {
    private const val API = "https://amp-api.music.apple.com"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36"

    fun search(context: Context, term: String, limit: Int = 25): List<MusicVideo> =
        searchPage(context, term, limit).videos

    fun searchPage(context: Context, term: String, limit: Int = 25, offset: Int = 0): VideoPage {
        val query = term.trim()
        val lim = pageLimit(limit)
        val off = pageOffset(offset)
        if (query.isEmpty()) return VideoPage(offset = off, limit = lim)
        val cfg = AmpConfig.load(context) ?: return VideoPage(offset = off, limit = lim, error = "Missing Apple Music configuration")
        val user = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() } ?: cfg.mediaUserToken
        if (user.isBlank()) return VideoPage(offset = off, limit = lim, error = "Not signed in to Apple Music")
        val q = URLEncoder.encode(query, "UTF-8")
        val storefront = storefront(context, cfg)
        val url = "$API/v1/catalog/$storefront/search?term=$q&types=music-videos&limit=$lim&offset=$off&l=en-GB"
        return try {
            val list = parseSearch(get(url, cfg.devToken, user))
            CadenceLog.i("video", "search '$query' offset=$off: ${list.size} results")
            page(list, off, lim)
        } catch (e: Exception) {
            CadenceLog.e("video", "catalog search '$query': ${e.message}")
            VideoPage(offset = off, limit = lim, error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun trendingPage(context: Context, limit: Int = 20, offset: Int = 0): VideoPage {
        val lim = pageLimit(limit)
        val off = pageOffset(offset)
        val cfg = AmpConfig.load(context) ?: return VideoPage(offset = off, limit = lim, error = "Missing Apple Music configuration")
        val user = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() } ?: cfg.mediaUserToken
        if (user.isBlank()) return VideoPage(offset = off, limit = lim, error = "Not signed in to Apple Music")
        return try {
            val body = get(
                "$API/v1/catalog/${storefront(context, cfg)}/charts?types=music-videos&limit=$lim&offset=$off&l=en-GB",
                cfg.devToken,
                user,
            )
            val charts = JSONObject(body).optJSONObject("results")?.optJSONArray("music-videos")
            val arr = charts?.optJSONObject(0)?.optJSONArray("data")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseOne) }
            page(list, off, lim)
        } catch (e: Exception) {
            CadenceLog.e("video", "charts: ${e.message}")
            VideoPage(offset = off, limit = lim, error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun artistVideosPage(context: Context, artistId: String, limit: Int = 25, offset: Int = 0): VideoPage {
        val lim = pageLimit(limit)
        val off = pageOffset(offset)
        if (artistId.isBlank() || !artistId.all { it.isDigit() }) return VideoPage(offset = off, limit = lim)
        val cfg = AmpConfig.load(context) ?: return VideoPage(offset = off, limit = lim, error = "Missing Apple Music configuration")
        val user = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() } ?: cfg.mediaUserToken
        if (user.isBlank()) return VideoPage(offset = off, limit = lim, error = "Not signed in to Apple Music")
        return try {
            val body = get(
                "$API/v1/catalog/${storefront(context, cfg)}/artists/$artistId/music-videos?limit=$lim&offset=$off&l=en-GB",
                cfg.devToken,
                user,
            )
            val arr = JSONObject(body).optJSONArray("data")
            val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseOne) }
            page(list, off, lim)
        } catch (e: Exception) {
            CadenceLog.e("video", "artist videos $artistId: ${e.message}")
            VideoPage(offset = off, limit = lim, error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun albumVideosPage(
        context: Context,
        albumTitle: String,
        artistName: String,
        albumId: String = "",
        trackTitles: List<String> = emptyList(),
        limit: Int = 25,
        offset: Int = 0,
    ): VideoPage {
        val lim = pageLimit(limit)
        val off = pageOffset(offset)
        val found = LinkedHashMap<String, MusicVideo>()
        if (albumId.isNotBlank() && albumId.all { it.isDigit() }) {
            val cfg = AmpConfig.load(context)
            val user = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() } ?: cfg?.mediaUserToken.orEmpty()
            if (cfg != null && user.isNotBlank()) {
                runCatching {
                    val body = get(
                        "$API/v1/catalog/${storefront(context, cfg)}/albums/$albumId?include=tracks,music-videos&l=en-GB",
                        cfg.devToken,
                        user,
                    )
                    val albumObj = JSONObject(body).optJSONArray("data")?.optJSONObject(0)
                    val rels = albumObj?.optJSONObject("relationships")
                    listOf("music-videos", "tracks").forEach { key ->
                        val arr = rels?.optJSONObject(key)?.optJSONArray("data")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                if (item.optString("type") == "music-videos") {
                                    parseOne(item)?.let { found.putIfAbsent(it.id, it) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (albumTitle.isNotBlank() && artistName.isNotBlank()) {
            val search = searchPage(context, "$artistName $albumTitle", lim, off)
            if (!search.isFailure) {
                val trackSet = trackTitles.map { it.trim().lowercase() }.toSet()
                search.videos.filter { v ->
                    v.albumName.equals(albumTitle, true) ||
                        v.title.equals(albumTitle, true) ||
                        (v.artist.equals(artistName, true) && v.title.trim().lowercase() in trackSet)
                }.forEach { found.putIfAbsent(it.id, it) }
            } else if (found.isEmpty()) {
                return search
            }
        }
        return page(found.values.toList(), off, lim)
    }

    fun videosOfArtistNamePage(context: Context, name: String, limit: Int = 25, offset: Int = 0): VideoPage {
        val lim = pageLimit(limit)
        val off = pageOffset(offset)
        if (name.isBlank()) return VideoPage(offset = off, limit = lim)
        val search = searchPage(context, name, lim, off)
        if (search.isFailure) return search
        return search.copy(videos = search.videos.filter { it.artist.equals(name, true) })
    }

    fun get(context: Context, videoId: String): MusicVideo? {
        val cfg = AmpConfig.load(context) ?: return null
        val user = SessionStore(context).load()?.accessToken?.takeIf { it.isNotBlank() } ?: cfg.mediaUserToken
        if (user.isBlank()) return null
        val storefront = storefront(context, cfg)
        val url = "$API/v1/catalog/$storefront/music-videos/${URLEncoder.encode(videoId, "UTF-8")}?include=albums&l=en-GB"
        return try {
            val obj = JSONObject(get(url, cfg.devToken, user))
            parseOne(obj.optJSONArray("data")?.optJSONObject(0) ?: return null)
        } catch (e: Exception) {
            CadenceLog.e("video", "catalog video $videoId: ${e.message}")
            null
        }
    }

    internal fun parseOne(o: JSONObject): MusicVideo? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val a = o.optJSONObject("attributes") ?: JSONObject()
        val previews = a.optJSONArray("previews")
        val preview = previews?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
            ?: previews?.optJSONObject(0)?.optString("hlsUrl")?.takeIf { it.isNotBlank() }
        val year = a.optString("releaseDate").take(4).toIntOrNull()
        val genre = a.optJSONArray("genreNames")?.optString(0)?.takeIf { it.isNotBlank() }
        val isExplicit = a.optString("contentRating").equals("explicit", ignoreCase = true)
        val editorial = a.optJSONObject("editorialArtwork")
        val rawArtwork = a.optJSONObject("artwork")?.optString("url")?.takeIf { it.isNotBlank() }
            ?: editorial?.optJSONObject("subscriptionHero")?.optString("url")?.takeIf { it.isNotBlank() }
            ?: editorial?.optJSONObject("superHeroWide")?.optString("url")?.takeIf { it.isNotBlank() }
            ?: previews?.optJSONObject(0)?.optJSONObject("artwork")?.optString("url")?.takeIf { it.isNotBlank() }
        val artworkUrl = rawArtwork?.replace("{w}", "600")?.replace("{h}", "600")
        val relAlbum = o.optJSONObject("relationships")?.optJSONObject("albums")?.optJSONArray("data")?.optJSONObject(0)
        val albumId = relAlbum?.optString("id")?.takeIf { it.isNotBlank() }
        val albumName = a.optString("albumName").ifBlank {
            relAlbum?.optJSONObject("attributes")?.optString("name").orEmpty()
        }
        return MusicVideo(
            id = id,
            title = a.optString("name"),
            artist = a.optString("artistName"),
            durationMs = a.optLong("durationInMillis"),
            has4K = a.optBoolean("has4K"),
            hasHDR = a.optBoolean("hasHDR"),
            albumName = albumName,
            albumId = albumId,
            artworkUrl = artworkUrl,
            previewUrl = preview,
            pageUrl = a.optString("url").takeIf { it.isNotBlank() },
            year = year,
            genre = genre,
            isExplicit = isExplicit,
        )
    }

    private fun storefront(context: Context, cfg: AmpConfig): String =
        cfg.storefront.takeIf { it.length == 2 }
            ?: SessionStore(context).storefront().takeIf { it.length == 2 }
            ?: "us"

    private fun pageLimit(limit: Int): Int = limit.coerceIn(1, 100)
    private fun pageOffset(offset: Int): Int = offset.coerceAtLeast(0)

    private fun page(videos: List<MusicVideo>, offset: Int, limit: Int, consumed: Int = videos.size): VideoPage =
        VideoPage(
            videos = videos,
            offset = offset,
            limit = limit,
            hasMore = consumed >= limit,
            nextOffset = offset + consumed,
        )

    private fun parseSearch(body: String): List<MusicVideo> {
        val root = JSONObject(body)
        val data = root.optJSONObject("results")?.optJSONObject("music-videos")?.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i -> data.optJSONObject(i)?.let(::parseOne) }
    }

    private fun get(url: String, devToken: String, userToken: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $devToken")
            setRequestProperty("media-user-token", userToken)
            setRequestProperty("X-Apple-Music-User-Token", userToken)
            setRequestProperty("Origin", "https://music.apple.com")
            setRequestProperty("Referer", "https://music.apple.com/")
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("GET catalog -> HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }
}
