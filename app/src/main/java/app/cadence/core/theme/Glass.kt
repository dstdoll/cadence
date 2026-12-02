package app.cadence.core.theme

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class GlassTokens(
    val fill: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val isBlurred: Boolean,
)

val LocalGlassEnabled = staticCompositionLocalOf { true }
val LocalGlassTokens = staticCompositionLocalOf<GlassTokens?> { null }
val LocalGlassBackdrop = staticCompositionLocalOf<GraphicsLayer?> { null }

/**
 * Computes theme-aware frosted-glass surface tokens from the active [ColorScheme].
 * Adapts automatically to Wallpaper, Artwork, Custom, and Monochrome palettes, as well as
 * Light, Dark, Pure Black, and High Contrast accessibility modes.
 */
fun resolveGlassColors(
    scheme: ColorScheme,
    dark: Boolean,
    pureBlack: Boolean,
    highContrast: Boolean,
    glassEnabled: Boolean,
    supportsBlur: Boolean,
): GlassTokens {
    if (!glassEnabled) {
        return GlassTokens(
            fill = scheme.surfaceContainerHigh,
            borderTop = scheme.outlineVariant.copy(alpha = 0.28f),
            borderBottom = scheme.outlineVariant.copy(alpha = 0.10f),
            isBlurred = false,
        )
    }
    val tintedBase = if (pureBlack && dark) {
        lerp(Color.Black, scheme.surfaceContainerLow, 0.42f)
    } else {
        lerp(scheme.surfaceContainerHigh, scheme.primary, if (dark) 0.06f else 0.04f)
    }
    val alpha = when {
        highContrast -> 0.92f
        supportsBlur -> if (dark) 0.72f else 0.76f
        else -> 0.90f
    }
    val borderTop = scheme.onSurface.copy(
        alpha = if (highContrast) 0.42f else if (dark) 0.20f else 0.40f,
    )
    val borderBottom = scheme.onSurface.copy(
        alpha = if (highContrast) 0.16f else 0.05f,
    )
    return GlassTokens(
        fill = tintedBase.copy(alpha = alpha),
        borderTop = borderTop,
        borderBottom = borderBottom,
        isBlurred = supportsBlur,
    )
}

@Composable
fun rememberGlassTokens(): GlassTokens {
    LocalGlassTokens.current?.let { return it }
    val scheme = MaterialTheme.colorScheme
    val glassEnabled = LocalGlassEnabled.current
    val reduceMotion = LocalReduceMotion.current
    val supportsBlur = ApiCompat.supportsRenderEffect() && !reduceMotion
    val dark = scheme.surface.red < 0.5f && scheme.surface.green < 0.5f && scheme.surface.blue < 0.5f
    return remember(scheme, dark, glassEnabled, supportsBlur) {
        resolveGlassColors(scheme, dark, pureBlack = false, highContrast = false, glassEnabled, supportsBlur)
    }
}

/** Records a composable's drawn pixels into [layer] so sibling glass overlays can blur it. */
fun Modifier.recordGlassBackdrop(layer: GraphicsLayer): Modifier = drawWithContent {
    layer.record {
        this@drawWithContent.drawContent()
    }
    drawLayer(layer)
}

/** Translucent glass styling without backdrop capture (safe inside `NavHost` child screens). */
@Composable
fun Modifier.cadenceGlassTint(
    shape: Shape,
    tokens: GlassTokens = rememberGlassTokens(),
): Modifier {
    val border = remember(tokens.borderTop, tokens.borderBottom) {
        Brush.verticalGradient(listOf(tokens.borderTop, tokens.borderBottom))
    }
    return this
        .clip(shape)
        .background(tokens.fill, shape)
        .border(1.dp, border, shape)
}

/**
 * Floating frosted-glass container that blurs the [backdrop] behind its exact root bounds on
 * Android 12+ and falls back to a translucent theme-tinted surface on older APIs or reduced motion.
 */
@Composable
fun CadenceGlassSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    tokens: GlassTokens = rememberGlassTokens(),
    backdrop: GraphicsLayer? = LocalGlassBackdrop.current,
    blurRadius: Dp = 22.dp,
    shadowElevation: Dp = 8.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    var boundsInRoot by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current
    val blurEffect: RenderEffect? = remember(tokens.isBlurred, blurRadius, density) {
        if (!tokens.isBlurred || !ApiCompat.supportsRenderEffect()) null
        else {
            val px = with(density) { blurRadius.toPx() }.coerceAtLeast(1f)
            AndroidRenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP).asComposeRenderEffect()
        }
    }
    val border = remember(tokens.borderTop, tokens.borderBottom) {
        Brush.verticalGradient(listOf(tokens.borderTop, tokens.borderBottom))
    }

    Box(
        modifier = modifier
            .shadow(shadowElevation, shape, clip = false)
            .clip(shape)
            .onGloballyPositioned { boundsInRoot = it.boundsInRoot() },
    ) {
        if (backdrop != null && blurEffect != null && !boundsInRoot.isEmpty) {
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        clip = true
                        this.shape = shape
                        renderEffect = blurEffect
                    }
                    .drawBehind {
                        translate(-boundsInRoot.left, -boundsInRoot.top) {
                            drawLayer(backdrop)
                        }
                    },
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(tokens.fill, shape)
                .border(1.dp, border, shape),
        )
        content()
    }
}
