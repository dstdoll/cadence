package app.cadence.backend.engine.stream

import java.net.URL
import java.nio.ByteBuffer
import java.util.Base64

/** One video variant from an HLS master playlist. */
data class HlsVariant(
    val url: String,
    val width: Int,
    val height: Int,
    val codecs: String,
    val range: String,
) {
    val hevc: Boolean get() = codecs.contains("hvc1", true) || codecs.contains("hev1", true)
    val hdr: Boolean get() = range.equals("PQ", true) || range.equals("HLG", true)
}

/**
 * Selects the highest-quality video variant supported by the device decoder and DRM level,
 * rewrites the HLS master to pair it with a stereo AAC audio group, and matches Widevine PSSH
 * key URIs across separate audio/video tracks.
 */
object VideoVariants {
    fun parse(master: String, masterUrl: String = ""): List<HlsVariant> {
        val lines = master.lineSequence().toList()
        val out = ArrayList<HlsVariant>()
        for (i in lines.indices) {
            val line = lines[i]
            if (!line.startsWith("#EXT-X-STREAM-INF")) continue
            val next = lines.getOrNull(i + 1)?.trim().orEmpty()
            val url = absoluteMedia(masterUrl, next) ?: continue
            val width = Regex("RESOLUTION=(\\d+)x(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val height = Regex("RESOLUTION=(\\d+)x(\\d+)").find(line)?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            val codecs = Regex("""CODECS="([^"]*)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
            val range = Regex("VIDEO-RANGE=([A-Z0-9]+)").find(line)?.groupValues?.getOrNull(1).orEmpty()
            out += HlsVariant(url, width, height, codecs, range)
        }
        return out
    }

    fun choose(
        variants: List<HlsVariant>,
        maxHeight: Int,
        allowHevc: Boolean,
        allowHdr: Boolean,
    ): HlsVariant? {
        fun allowed(v: HlsVariant, hevc: Boolean, hdr: Boolean) =
            v.height in 1..maxHeight && (hevc || !v.hevc) && (hdr || !v.hdr)

        fun best(hevc: Boolean, hdr: Boolean): HlsVariant? =
            variants.filter { allowed(it, hevc, hdr) }
                .maxByOrNull { it.width * 1000 + (if (it.hevc) 10 else 0) + (if (it.hdr) 5 else 0) }

        return best(allowHevc, allowHdr)
            ?: best(allowHevc, true)
            ?: best(true, true)
            ?: variants.filter { it.height in 1..maxHeight }.maxByOrNull { it.width }
            ?: variants.minByOrNull { it.height }
    }

    /**
     * Builds a single-variant HLS master playlist pairing [chosenVariantUrl] with a stereo AAC
     * audio rendition (rewriting `AUDIO="..."` away from Atmos/AC-3 groups when needed).
     */
    fun playbackMaster(rawMaster: String, masterUrl: String, chosenVariantUrl: String): String {
        val lines = rawMaster.lineSequence().map { it.trimEnd() }.toList()
        var streamInf: String? = null
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val next = lines.getOrNull(i + 1)?.trim().orEmpty()
            val resolved = absoluteMedia(masterUrl, next) ?: next
            val same = resolved == chosenVariantUrl ||
                resolved.substringBefore('?') == chosenVariantUrl.substringBefore('?') ||
                next == chosenVariantUrl
            if (same) {
                streamInf = lines[i]
                break
            }
        }
        val allAudio = lines.filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") }
        val group = Regex("""AUDIO="([^"]+)"""").find(streamInf.orEmpty())?.groupValues?.getOrNull(1)
        val audio = allAudio.filter { group == null || it.contains("""GROUP-ID="$group"""") }
        val stereoInGroup = audio.filter(::isStereoAac)
        var effectiveStreamInf = streamInf
        val playable = if (stereoInGroup.isNotEmpty()) {
            stereoInGroup
        } else {
            val allStereo = allAudio.filter(::isStereoAac)
            if (allStereo.isNotEmpty()) {
                val preferred = allStereo.firstOrNull { it.contains("DEFAULT=YES") }
                    ?: allStereo.firstOrNull {
                        val gid = attr(it, "GROUP-ID")
                        gid.contains("stereo", ignoreCase = true) || gid.contains("aac", ignoreCase = true)
                    }
                    ?: allStereo.first()
                val targetGroup = attr(preferred, "GROUP-ID")
                if (targetGroup.isNotEmpty() && effectiveStreamInf != null) {
                    effectiveStreamInf = if (effectiveStreamInf.contains(Regex("""AUDIO="[^"]*""""))) {
                        effectiveStreamInf.replace(Regex("""AUDIO="[^"]*""""), """AUDIO="$targetGroup"""")
                    } else {
                        """$effectiveStreamInf,AUDIO="$targetGroup""""
                    }
                }
                if (targetGroup.isNotEmpty()) {
                    allStereo.filter { attr(it, "GROUP-ID") == targetGroup }
                } else {
                    allStereo
                }
            } else {
                audio
            }
        }
        val out = ArrayList<String>()
        out += "#EXTM3U"
        lines.firstOrNull { it.startsWith("#EXT-X-VERSION") }?.let { out += it }
        lines.firstOrNull { it.startsWith("#EXT-X-INDEPENDENT-SEGMENTS") }?.let { out += it }
        out += markDefault(playable.map { rewriteMediaUris(it, masterUrl) })
        if (effectiveStreamInf != null) {
            out += effectiveStreamInf
            out += chosenVariantUrl
        }
        return out.joinToString("\n") + "\n"
    }

    fun absoluteMedia(base: String, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://") || trimmed.startsWith("data:")) return trimmed
        if (base.isBlank()) return null
        return runCatching { URL(URL(base), trimmed).toString() }.getOrNull()
    }

    /**
     * Selects the Widevine key URI matching [psshBodies] (exact byte match first, then 16-byte
     * PSSH KID fallback) so distinct audio and video keys route to their respective URIs.
     */
    fun selectKeyUri(psshBodies: List<ByteArray>, videoUri: String, audioUri: String?): String {
        val uris = listOfNotNull(
            videoUri.takeIf { it.isNotBlank() },
            audioUri?.takeIf { it.isNotBlank() && it != videoUri },
        )
        if (uris.size <= 1) return videoUri
        val payloads = uris.mapNotNull { uri -> dataUriPayload(uri)?.let { uri to it } }
        for (body in psshBodies) {
            if (body.isEmpty()) continue
            for ((uri, embedded) in payloads) {
                if (body.contentEquals(embedded) || containsBytes(embedded, body) || containsBytes(body, embedded)) return uri
            }
        }
        val uriKids = payloads.map { (uri, embedded) -> uri to extractPsshKids(embedded) }
        for (body in psshBodies) {
            if (body.isEmpty()) continue
            val bodyKids = extractPsshKids(body)
            if (bodyKids.isEmpty()) continue
            for ((uri, eKids) in uriKids) {
                if (bodyKids.any { bk -> eKids.any { ek -> bk.contentEquals(ek) } }) return uri
            }
        }
        return videoUri
    }

    private fun isStereoAac(line: String): Boolean {
        val codecs = attr(line, "CODECS")
        val groupId = attr(line, "GROUP-ID")
        val name = attr(line, "NAME")
        val channels = attr(line, "CHANNELS")
        val rejectRe = Regex("ec-3|ac-3|ac-4|ec3|ac3|atmos", RegexOption.IGNORE_CASE)
        if (rejectRe.containsMatchIn(codecs) || rejectRe.containsMatchIn(groupId) || rejectRe.containsMatchIn(name)) {
            return false
        }
        if (channels.startsWith("6") || channels.startsWith("8") || channels.startsWith("16") ||
            channels.contains("JOC", ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    private fun attr(line: String, key: String): String =
        Regex("""$key="([^"]*)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()

    private fun extractPsshKids(data: ByteArray): List<ByteArray> {
        val psshIdx = (0..data.size - 4).firstOrNull {
            data[it] == 'p'.code.toByte() && data[it + 1] == 's'.code.toByte() &&
                data[it + 2] == 's'.code.toByte() && data[it + 3] == 'h'.code.toByte()
        }
        val proto = if (psshIdx != null && psshIdx >= 4 && data.size >= psshIdx + 24) {
            val version = data[psshIdx + 4].toInt() and 0xFF
            var pos = psshIdx + 4 + 4 + 16
            if (version >= 1 && data.size >= pos + 4) {
                val kidCount = ByteBuffer.wrap(data, pos, 4).int.coerceIn(0, 16)
                pos += 4
                val list = ArrayList<ByteArray>(kidCount)
                repeat(kidCount) {
                    if (pos + 16 <= data.size) {
                        list += data.copyOfRange(pos, pos + 16)
                        pos += 16
                    }
                }
                if (list.isNotEmpty()) return list
            }
            if (data.size >= pos + 4) {
                val len = ByteBuffer.wrap(data, pos, 4).int.coerceAtLeast(0)
                val start = pos + 4
                val end = (start + len).coerceAtMost(data.size)
                data.copyOfRange(start, end)
            } else data
        } else data

        val kids = ArrayList<ByteArray>()
        var i = 0
        while (i + 17 < proto.size) {
            if (proto[i] == 0x12.toByte() && proto[i + 1] == 0x10.toByte()) {
                kids += proto.copyOfRange(i + 2, i + 18)
                i += 18
            } else {
                i++
            }
        }
        return kids
    }

    private fun dataUriPayload(uri: String): ByteArray? {
        val b64 = uri.substringAfter("base64,", "").takeIf { uri.startsWith("data:") && it.isNotBlank() } ?: return null
        return runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun rewriteMediaUris(line: String, masterUrl: String): String {
        val uriRegex = Regex("""URI="([^"]+)"""")
        return uriRegex.replace(line) { m ->
            val abs = absoluteMedia(masterUrl, m.groupValues[1]) ?: m.groupValues[1]
            """URI="$abs""""
        }
    }

    private fun markDefault(audioLines: List<String>): List<String> {
        if (audioLines.isEmpty() || audioLines.any { it.contains("DEFAULT=YES") }) return audioLines
        return audioLines.mapIndexed { idx, line ->
            if (idx != 0) line
            else if (line.contains("DEFAULT=NO")) line.replace("DEFAULT=NO", "DEFAULT=YES")
            else "$line,DEFAULT=YES"
        }
    }
}
