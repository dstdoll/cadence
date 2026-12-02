package app.cadence.backend.model

/** One music video exposed by the catalog. The preview is a clear trailer; full playback uses Widevine HLS. */
data class MusicVideo(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val has4K: Boolean,
    val hasHDR: Boolean,
    val albumName: String = "",
    val albumId: String? = null,
    val artworkUrl: String?,
    val previewUrl: String?,
    val pageUrl: String?,
    val year: Int? = null,
    val genre: String? = null,
    val isExplicit: Boolean = false,
)

/** One paginated slice of a music video listing. */
data class VideoPage(
    val videos: List<MusicVideo> = emptyList(),
    val offset: Int = 0,
    val limit: Int = 25,
    val hasMore: Boolean = false,
    val nextOffset: Int = offset,
    val error: String? = null,
) {
    val isFailure: Boolean get() = error != null
}
