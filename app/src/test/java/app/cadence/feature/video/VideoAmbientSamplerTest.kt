package app.cadence.feature.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VideoAmbientSamplerTest {
    @Test
    fun extractsVibrantTopAndBottomEdgeColors() {
        val w = 8
        val h = 6
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            when {
                y < 2 -> 0xFFE63946.toInt() // warm red top
                y >= 4 -> 0xFF1D3557.toInt() // deep blue bottom
                else -> 0xFFF4A261.toInt() // amber center
            }
        }
        val palette = extractAmbientPalette(pixels, w, h)
        assertEquals(0xFFE63946.toInt(), palette.topArgb)
        assertEquals(0xFF1D3557.toInt(), palette.bottomArgb)
        assertNotEquals(palette.topArgb, palette.bottomArgb)
    }

    @Test
    fun emptyOrTooSmallInputFallsBackToNeutralDark() {
        val empty = extractAmbientPalette(intArrayOf(), 0, 0)
        assertEquals(0xFF121216.toInt(), empty.topArgb)
        assertEquals(0xFF121216.toInt(), empty.bottomArgb)
    }
}
