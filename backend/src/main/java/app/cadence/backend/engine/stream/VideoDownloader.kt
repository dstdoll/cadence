package app.cadence.backend.engine.stream

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import app.cadence.backend.engine.CadenceLog
import app.cadence.backend.model.Lyrics
import app.cadence.backend.model.MusicVideo
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Saves clear music video previews (`.mp4`) and optional subtitle sidecars (`.srt`/`.vtt`/`.lrc`/`.ttml`)
 * to `Movies/Cadence/<Artist>/` (via [MediaStore.Video.Media]) or a custom SAF `treeUri`.
 */
object VideoDownloader {
    data class SaveResult(val savedPathLabel: String, val subtitleSaved: Boolean)

    fun savePreviewAndSubtitles(
        context: Context,
        video: MusicVideo,
        treeUri: String?,
        lyrics: Lyrics,
        saveExternalSubtitle: Boolean,
        subtitleFormat: String,
    ): SaveResult {
        val previewUrl = video.previewUrl?.takeIf { it.isNotBlank() }
            ?: throw IOException("No downloadable clear preview stream for ${video.title}")
        val artistDir = sanitize(video.artist.ifBlank { "Unknown Artist" })
        val baseName = sanitize(video.title.ifBlank { video.id })
        val videoBytes = downloadBytes(previewUrl)
        val subText = if (saveExternalSubtitle) SubtitleFormatter.format(lyrics, subtitleFormat) else ""
        val ext = subtitleFormat.lowercase().ifBlank { "srt" }

        if (!treeUri.isNullOrBlank()) {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
                ?: throw IOException("Cannot open selected video folder")
            val subDir = root.findFile(artistDir)?.takeIf { it.isDirectory }
                ?: root.createDirectory(artistDir)
                ?: root
            subDir.findFile("$baseName.mp4")?.delete()
            val outDoc = subDir.createFile("video/mp4", "$baseName.mp4")
                ?: throw IOException("Failed to create $baseName.mp4 in selected folder")
            context.contentResolver.openOutputStream(outDoc.uri)?.use { it.write(videoBytes) }
                ?: throw IOException("Failed to write $baseName.mp4")
            var subWritten = false
            if (subText.isNotBlank()) {
                subDir.findFile("$baseName.$ext")?.delete()
                subDir.createFile("text/plain", "$baseName.$ext")?.let { subDoc ->
                    context.contentResolver.openOutputStream(subDoc.uri)?.use {
                        it.write(subText.toByteArray(Charsets.UTF_8))
                        subWritten = true
                    }
                }
            }
            CadenceLog.i("video", "saved preview to SAF $artistDir/$baseName.mp4 sub=$subWritten")
            return SaveResult("$artistDir/$baseName.mp4", subWritten)
        }

        val relPath = "${Environment.DIRECTORY_MOVIES}/Cadence/$artistDir"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$baseName.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, relPath)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore rejected $baseName.mp4")
        try {
            resolver.openOutputStream(uri)?.use { it.write(videoBytes) }
                ?: throw IOException("Failed to write MediaStore video")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        var subWritten = false
        if (subText.isNotBlank()) {
            val subValues = ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, "$baseName.$ext")
                put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Cadence/Subtitles/$artistDir")
            }
            runCatching {
                resolver.insert(MediaStore.Files.getContentUri("external"), subValues)?.let { subUri ->
                    resolver.openOutputStream(subUri)?.use {
                        it.write(subText.toByteArray(Charsets.UTF_8))
                        subWritten = true
                    }
                }
            }
        }
        CadenceLog.i("video", "saved preview to $relPath/$baseName.mp4 sub=$subWritten")
        return SaveResult("$relPath/$baseName.mp4", subWritten)
    }

    private fun downloadBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        return try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} fetching video")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun sanitize(raw: String): String =
        raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "video" }
}
