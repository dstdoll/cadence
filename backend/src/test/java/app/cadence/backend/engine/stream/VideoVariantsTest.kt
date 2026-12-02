package app.cadence.backend.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

class VideoVariantsTest {
    private val master = """
        #EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=3840x2160,CODECS="hvc1.2.4.L153",VIDEO-RANGE=PQ
        https://mvod.itunes.apple.com/4k-hdr.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=3840x2160,CODECS="hvc1.1.6.L150",VIDEO-RANGE=SDR
        https://mvod.itunes.apple.com/4k-sdr.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=3,RESOLUTION=1920x1080,CODECS="avc1.640028",VIDEO-RANGE=SDR
        https://mvod.itunes.apple.com/1080-avc.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=4,RESOLUTION=1280x720,CODECS="avc1.64001f",VIDEO-RANGE=SDR
        https://mvod.itunes.apple.com/720-avc.m3u8
    """.trimIndent()

    @Test
    fun deviceWithoutHevcOrHdrSelects1080pAvc() {
        val list = VideoVariants.parse(master)
        val chosen = VideoVariants.choose(list, maxHeight = 1080, allowHevc = false, allowHdr = false)
        assertEquals("https://mvod.itunes.apple.com/1080-avc.m3u8", chosen?.url)
    }

    @Test
    fun deviceWithHevcAnd4kWithoutHdrSelects4kSdr() {
        val chosen = VideoVariants.choose(VideoVariants.parse(master), maxHeight = 2160, allowHevc = true, allowHdr = false)
        assertEquals("https://mvod.itunes.apple.com/4k-sdr.m3u8", chosen?.url)
    }

    @Test
    fun deviceWithHevcAndHdrSelects4kHdr() {
        val chosen = VideoVariants.choose(VideoVariants.parse(master), maxHeight = 2160, allowHevc = true, allowHdr = true)
        assertEquals("https://mvod.itunes.apple.com/4k-hdr.m3u8", chosen?.url)
    }

    @Test
    fun playbackMasterKeepsStereoAudioAndDropsAtmosGroup() {
        val hls = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-INDEPENDENT-SEGMENTS
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="atmos",NAME="Atmos",CHANNELS="16/JOC",CODECS="ec-3",URI="https://mvod.itunes.apple.com/atmos.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="stereo-aac",NAME="Stereo",DEFAULT=NO,AUTOSELECT=YES,CHANNELS="2",URI="https://mvod.itunes.apple.com/stereo.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=9,RESOLUTION=3840x2160,CODECS="hvc1.2.4.L153",AUDIO="atmos"
            https://mvod.itunes.apple.com/4k-hdr.m3u8
        """.trimIndent()
        val out = VideoVariants.playbackMaster(hls, "https://mvod.itunes.apple.com/master.m3u8", "https://mvod.itunes.apple.com/4k-hdr.m3u8")
        assertTrue(out.contains("stereo.m3u8"))
        assertFalse(out.contains("atmos.m3u8"))
        assertTrue(out.contains("""AUDIO="stereo-aac""""))
        assertTrue(out.contains("DEFAULT=YES"))
    }

    @Test
    fun relativeMediaUrisAreResolvedAgainstMaster() {
        val hls = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="stereo",NAME="Stereo",DEFAULT=NO,URI="audio/stereo.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=3,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="stereo"
            video/720.m3u8
        """.trimIndent()
        val base = "https://mvod.itunes.apple.com/v/master.m3u8"
        val chosen = VideoVariants.parse(hls, base).single().url
        assertEquals("https://mvod.itunes.apple.com/v/video/720.m3u8", chosen)
        val out = VideoVariants.playbackMaster(hls, base, chosen)
        assertTrue(out.contains("https://mvod.itunes.apple.com/v/audio/stereo.m3u8"))
        assertTrue(out.contains("DEFAULT=YES"))
    }

    @Test
    fun selectKeyUriMatchesAudioByPsshBytesAndKidFallback() {
        fun wrapPssh(proto: ByteArray): ByteArray {
            val total = 12 + 16 + 4 + proto.size
            return ByteBuffer.allocate(total)
                .putInt(total)
                .put("pssh".toByteArray(Charsets.US_ASCII))
                .putInt(0)
                .put(ByteArray(16) { 0x11 })
                .putInt(proto.size)
                .put(proto)
                .array()
        }
        val kid = ByteArray(16) { (it + 1).toByte() }
        val videoKid = ByteArray(16) { 0x7F }
        val videoUri = "data:text/plain;base64," + Base64.getEncoder().encodeToString(wrapPssh(byteArrayOf(0x12, 0x10) + videoKid))
        val audioUri = "data:text/plain;base64," + Base64.getEncoder().encodeToString(wrapPssh(byteArrayOf(0x12, 0x10) + kid))
        val psshBody = byteArrayOf(0x08, 0x01, 0x12, 0x10) + kid
        assertEquals(audioUri, VideoVariants.selectKeyUri(listOf(psshBody), videoUri, audioUri))
        assertEquals(videoUri, VideoVariants.selectKeyUri(listOf(byteArrayOf(0x7E, 0x7D)), videoUri, audioUri))
    }
}
