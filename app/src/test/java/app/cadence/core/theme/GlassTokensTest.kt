package app.cadence.core.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTokensTest {
    private val dark = darkColorScheme(
        primary = Color(0xFFFA2D48),
        surfaceContainerHigh = Color(0xFF28282C),
        surfaceContainerLow = Color(0xFF1A1A1E),
        onSurface = Color(0xFFF2F2F7),
    )

    private val light = lightColorScheme(
        primary = Color(0xFFFA2D48),
        surfaceContainerHigh = Color(0xFFEBEBF0),
        surfaceContainerLow = Color(0xFFF5F5F7),
        onSurface = Color(0xFF1C1C1E),
    )

    @Test
    fun darkBlurUsesTranslucentPrimaryTintedFillAndTopSpecularBorder() {
        val tokens = resolveGlassColors(
            scheme = dark,
            dark = true,
            pureBlack = false,
            highContrast = false,
            glassEnabled = true,
            supportsBlur = true,
        )
        assertTrue(tokens.fill.alpha in 0.65f..0.82f)
        assertTrue(tokens.borderTop.alpha > tokens.borderBottom.alpha)
        assertTrue(tokens.fill.red > dark.surfaceContainerHigh.red)
    }

    @Test
    fun lightModePreservesBrightFrostedSurface() {
        val tokens = resolveGlassColors(
            scheme = light,
            dark = false,
            pureBlack = false,
            highContrast = false,
            glassEnabled = true,
            supportsBlur = true,
        )
        assertTrue(tokens.fill.alpha in 0.68f..0.85f)
        assertTrue(tokens.fill.red > 0.7f && tokens.fill.green > 0.7f)
        assertTrue(tokens.borderTop.alpha > tokens.borderBottom.alpha)
    }

    @Test
    fun pureBlackAndHighContrastMaintainLegibility() {
        val pureBlackTokens = resolveGlassColors(
            scheme = dark,
            dark = true,
            pureBlack = true,
            highContrast = false,
            glassEnabled = true,
            supportsBlur = true,
        )
        assertTrue(pureBlackTokens.fill.red < 0.15f)
        assertTrue(pureBlackTokens.fill.alpha in 0.62f..0.80f)

        val highContrastTokens = resolveGlassColors(
            scheme = dark,
            dark = true,
            pureBlack = false,
            highContrast = true,
            glassEnabled = true,
            supportsBlur = true,
        )
        assertTrue(highContrastTokens.fill.alpha >= 0.90f)
    }

    @Test
    fun disabledGlassFallsBackToOpaqueSurface() {
        val solid = resolveGlassColors(
            scheme = dark,
            dark = true,
            pureBlack = false,
            highContrast = false,
            glassEnabled = false,
            supportsBlur = true,
        )
        assertEquals(1f, solid.fill.alpha, 0.001f)
        assertEquals(dark.surfaceContainerHigh, solid.fill)
    }
}
