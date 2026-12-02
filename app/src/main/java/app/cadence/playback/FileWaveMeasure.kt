package app.cadence.playback

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import app.cadence.backend.wave.LiveWave
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Decodes a cached audio file off the audio thread using [MediaExtractor] + [MediaCodec] to
 * compute a whole-track [LiveWave.SEGMENTS] waveform for [WaveHub.publishFileWave].
 */
class FileWaveMeasure(
    private val onMeasured: (trackId: String, levels: IntArray) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val measuredIds = HashSet<String>()
    private var currentJob: Job? = null
    private var inFlightId: String? = null

    fun measureFile(trackId: String, file: File) {
        if (!file.isFile || file.length() <= 0L) return
        synchronized(measuredIds) {
            if (trackId in measuredIds || trackId == inFlightId) return
            inFlightId = trackId
        }
        currentJob?.cancel()
        currentJob = scope.launch {
            val levels = runCatching { decodeRmsLevels(file) }.getOrNull()
            synchronized(measuredIds) {
                if (inFlightId == trackId) inFlightId = null
                if (levels != null) measuredIds.add(trackId)
            }
            if (levels != null && isActive) onMeasured(trackId, levels)
        }
    }

    fun close() {
        currentJob?.cancel()
        scope.cancel()
    }

    private fun decodeRmsLevels(file: File): IntArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs <= 0L) return null
            extractor.selectTrack(trackIndex)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val segments = LiveWave.SEGMENTS
            val sumSq = DoubleArray(segments)
            val counts = LongArray(segments)
            var channels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
            var sampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100).coerceAtLeast(1)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx) ?: continue
                        val read = extractor.readSampleData(buf, 0)
                        if (read < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        channels = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
                        sampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            val frameCount = info.size / (2 * channels)
                            val baseUs = info.presentationTimeUs
                            for (f in 0 until frameCount) {
                                var frameSq = 0.0
                                for (c in 0 until channels) {
                                    val s = outBuf.short / 32768.0
                                    frameSq += s * s
                                }
                                val tUs = baseUs + f * 1_000_000L / sampleRate
                                val seg = ((tUs.toDouble() / durationUs) * segments).toInt().coerceIn(0, segments - 1)
                                sumSq[seg] += frameSq / channels
                                counts[seg]++
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }

            val rms = DoubleArray(segments)
            var nonZero = 0
            for (i in 0 until segments) {
                if (counts[i] > 0) {
                    rms[i] = sqrt(sumSq[i] / counts[i])
                    nonZero++
                }
            }
            if (nonZero < 8) return null
            val sorted = rms.copyOf()
            val ref = LiveWave.percentile(sorted, segments, 0.995).coerceAtLeast(1e-6)
            return IntArray(segments) { i -> LiveWave.curve(rms[i] / ref) }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback
}
