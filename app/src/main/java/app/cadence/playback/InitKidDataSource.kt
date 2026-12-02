package app.cadence.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource

/**
 * Patches `tenc` `default_KID` boxes inside HLS fMP4 initialization segments in flight to match
 * the Widevine PSSH `content_id` expected by the license, supporting distinct video & audio KIDs.
 */
@OptIn(UnstableApi::class)
class InitKidDataSource(
    private val headers: Map<String, String>,
    private val kid: ByteArray,
    private val masterUri: String? = null,
    private val masterBody: ByteArray? = null,
    private val kidsByUrl: Map<String, ByteArray> = emptyMap(),
) : BaseDataSource(true) {
    private val inner = DefaultHttpDataSource.Factory()
        .setDefaultRequestProperties(headers)
        .setAllowCrossProtocolRedirects(true)
        .createDataSource()
    private var patched: ByteArray? = null
    private var offset = 0
    private var delegated = false
    private var openedUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        openedUri = dataSpec.uri
        val uri = dataSpec.uri.toString()
        if (masterUri != null && uri == masterUri && masterBody != null) {
            delegated = false
            patched = masterBody
            offset = dataSpec.position.toInt().coerceAtLeast(0)
            transferStarted(dataSpec)
            return (masterBody.size - offset).toLong().coerceAtLeast(0)
        }
        val n = inner.open(dataSpec)
        val ranged = dataSpec.position != 0L
        val matchedKid = kidsByUrl[uri] ?: kidsByUrl[uri.substringBefore('?')]
        val shouldPatch = !ranged &&
            ((matchedKid != null && matchedKid.size == 16) || (kidsByUrl.isEmpty() && kid.size == 16)) &&
            (n == C.LENGTH_UNSET.toLong() || n in 1..MAX_INIT_BYTES)
        if (shouldPatch) {
            val useKid = matchedKid ?: kid
            delegated = false
            val out = if (n == C.LENGTH_UNSET.toLong()) {
                val baos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                while (baos.size() < MAX_INIT_BYTES) {
                    val maxRead = minOf(buf.size, (MAX_INIT_BYTES - baos.size()).toInt())
                    val c = inner.read(buf, 0, maxRead)
                    if (c < 0) break
                    baos.write(buf, 0, c)
                }
                inner.close()
                baos.toByteArray()
            } else {
                val bytes = ByteArray(n.toInt())
                var read = 0
                while (read < bytes.size) {
                    val c = inner.read(bytes, read, bytes.size - read)
                    if (c < 0) break
                    read += c
                }
                inner.close()
                bytes.copyOf(read)
            }
            if (looksLikeInit(out) && patchTenc(out, useKid)) {
                app.cadence.backend.engine.CadenceLog.i("video", "init tenc patched bytes=${out.size}")
            }
            patched = out
            offset = 0
            transferStarted(dataSpec)
            return out.size.toLong()
        }
        delegated = true
        transferStarted(dataSpec)
        return n
    }

    override fun read(buffer: ByteArray, off: Int, length: Int): Int {
        if (delegated) return inner.read(buffer, off, length)
        val data = patched ?: return C.RESULT_END_OF_INPUT
        if (offset >= data.size) return C.RESULT_END_OF_INPUT
        val n = minOf(length, data.size - offset)
        System.arraycopy(data, offset, buffer, off, n)
        offset += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        patched = null
        if (delegated) inner.close()
        delegated = false
        transferEnded()
    }

    private fun looksLikeInit(data: ByteArray): Boolean {
        if (data.size >= 8 && data[4] == 'f'.code.toByte() && data[5] == 't'.code.toByte() &&
            data[6] == 'y'.code.toByte() && data[7] == 'p'.code.toByte()
        ) return true
        val window = minOf(data.size, 65_536)
        for (i in 0 until window - 4) {
            if (data[i] == 'm'.code.toByte() && data[i + 1] == 'o'.code.toByte() &&
                data[i + 2] == 'o'.code.toByte() && data[i + 3] == 'v'.code.toByte()
            ) return true
        }
        return false
    }

    private fun patchTenc(data: ByteArray, kid: ByteArray): Boolean {
        if (kid.size != 16) return false
        var i = 0
        while (i + 12 < data.size) {
            if (data[i] == 't'.code.toByte() && data[i + 1] == 'e'.code.toByte() &&
                data[i + 2] == 'n'.code.toByte() && data[i + 3] == 'c'.code.toByte()
            ) {
                val at = i + 4 + 8
                if (at + 16 <= data.size) {
                    System.arraycopy(kid, 0, data, at, 16)
                    return true
                }
            }
            i++
        }
        return false
    }

    private companion object {
        const val MAX_INIT_BYTES = 1_500_000L
    }
}

@OptIn(UnstableApi::class)
fun initKidFactory(
    headers: Map<String, String>,
    kid: ByteArray,
    masterUri: String? = null,
    masterBody: ByteArray? = null,
    kidsByUrl: Map<String, ByteArray> = emptyMap(),
): DataSource.Factory =
    DataSource.Factory { InitKidDataSource(headers, kid, masterUri, masterBody, kidsByUrl) }
