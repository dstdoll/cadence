package app.cadence.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import app.cadence.backend.engine.stream.VideoStreamPlayback

/** Serves synthetic FairPlay-decrypted HLS playlists and fMP4 segments from [VideoStreamPlayback]. */
@OptIn(UnstableApi::class)
class VideoStreamDataSource(private val context: Context) : BaseDataSource(true) {
    private var uri: String? = null
    private var data: ByteArray? = null
    private var offset = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri.toString()
        transferInitializing(dataSpec)
        val bytes = VideoStreamPlayback.payload(context, uri!!)
        val pos = dataSpec.position.toInt().coerceAtLeast(0)
        if (pos > bytes.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        data = bytes
        offset = pos
        opened = true
        transferStarted(dataSpec)
        return (bytes.size - pos).toLong()
    }

    override fun read(buffer: ByteArray, dstOffset: Int, length: Int): Int {
        if (length == 0) return 0
        val bytes = data ?: return C.RESULT_END_OF_INPUT
        val remaining = bytes.size - offset
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length, remaining)
        System.arraycopy(bytes, offset, buffer, dstOffset, count)
        offset += count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri?.let(Uri::parse)

    override fun close() {
        uri = null
        data = null
        offset = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

@OptIn(UnstableApi::class)
class VideoStreamDataSourceFactory(private val context: Context) : DataSource.Factory {
    override fun createDataSource(): DataSource = VideoStreamDataSource(context)
}
