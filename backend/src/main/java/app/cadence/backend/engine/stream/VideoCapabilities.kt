package app.cadence.backend.engine.stream

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaDrm
import android.view.Display
import android.view.WindowManager
import java.util.UUID

/** User-configured HDR preference (`"auto"`, `"on"`, `"off"`), synced from Settings. */
object HdrMode {
    @Volatile var mode: String = "auto"
}

/** Device decode, display HDR, and Widevine security level capabilities for music video selection. */
data class VideoCapabilities(
    val maxHeight: Int,
    val hevc: Boolean,
    val hdr: Boolean,
    val widevineLevel: String?,
) {
    companion object {
        private val SIZES = listOf(
            2160 to (3840 to 2160),
            1440 to (2560 to 1440),
            1080 to (1920 to 1080),
            720 to (1280 to 720),
            480 to (854 to 480),
        )

        fun of(context: Context): VideoCapabilities {
            var avcMax = 0
            var hevcMax = 0
            runCatching {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (info.isEncoder) continue
                    for (type in info.supportedTypes) {
                        val max = maxHeightFor(info, type) ?: continue
                        when (type) {
                            "video/avc" -> avcMax = maxOf(avcMax, max)
                            "video/hevc" -> hevcMax = maxOf(hevcMax, max)
                            else -> Unit
                        }
                    }
                }
            }
            val screenHdr = runCatching {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val display: Display = wm.defaultDisplay
                val types = display.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()
                types.any { it == Display.HdrCapabilities.HDR_TYPE_HDR10 || it == Display.HdrCapabilities.HDR_TYPE_HLG }
            }.getOrDefault(false)
            val hdr = when (HdrMode.mode) {
                "on" -> true
                "off" -> false
                else -> screenHdr
            }
            val level = runCatching {
                val drm = MediaDrm(UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
                val l = drm.getPropertyString("securityLevel")
                drm.release()
                l
            }.getOrNull()
            val decoderMax = maxOf(avcMax, hevcMax, 0)
            val drmMax = if (level == "L3") 1080 else 4320
            val cap = minOf(decoderMax.takeIf { it > 0 } ?: 1080, drmMax)
            return VideoCapabilities(cap, hevcMax > 0, hdr, level)
        }

        private fun maxHeightFor(info: MediaCodecInfo, type: String): Int? {
            val vc = info.getCapabilitiesForType(type).videoCapabilities ?: return null
            for ((height, dims) in SIZES) {
                if (vc.isSizeSupported(dims.first, dims.second)) return height
            }
            return null
        }
    }
}
