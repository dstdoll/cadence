package app.cadence.backend.api

import app.cadence.backend.model.Lyrics
import app.cadence.backend.model.MusicVideo
import app.cadence.backend.model.VideoPage

/** Catalog & preference interface for music videos exposed to the app module. */
interface VideoService {
    suspend fun search(query: String, limit: Int = 25, offset: Int = 0): VideoPage
    suspend fun charts(limit: Int = 20, offset: Int = 0): VideoPage
    suspend fun artistVideos(artistId: String, artistName: String = "", limit: Int = 25, offset: Int = 0): VideoPage
    suspend fun albumVideos(
        albumTitle: String,
        artistName: String,
        albumId: String = "",
        trackTitles: List<String> = emptyList(),
        limit: Int = 25,
        offset: Int = 0,
    ): VideoPage
    suspend fun get(videoId: String): MusicVideo?
    suspend fun savePreview(
        video: MusicVideo,
        treeUri: String?,
        lyrics: Lyrics,
        saveExternalSubtitle: Boolean,
        subtitleFormat: String,
    ): Result<String>
    fun setHdrMode(mode: String)
}
