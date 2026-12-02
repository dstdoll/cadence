package app.cadence.feature.video

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

data class AmbientPalette(val topArgb: Int, val bottomArgb: Int)

private const val DEFAULT_DARK_ARGB = 0xFF121216.toInt()
private const val SAMPLE_W = 24
private const val SAMPLE_H = 14

/**
 * Extracts dominant top-edge and bottom-edge colors from a downscaled ARGB frame buffer.
 * Pure Kotlin so it can be unit-tested on the JVM without Android Bitmap dependencies.
 */
fun extractAmbientPalette(pixels: IntArray, width: Int, height: Int): AmbientPalette {
    if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
        return AmbientPalette(DEFAULT_DARK_ARGB, DEFAULT_DARK_ARGB)
    }
    val topEndRow = (height / 3).coerceAtLeast(1)
    val bottomStartRow = ((height * 2) / 3).coerceIn(0, height - 1)
    val top = regionDominant(pixels, width, 0, topEndRow)
    val bottom = regionDominant(pixels, width, bottomStartRow, height)
    return AmbientPalette(top, bottom)
}

private fun regionDominant(pixels: IntArray, width: Int, startRow: Int, endRow: Int): Int {
    var bestColor = DEFAULT_DARK_ARGB
    var bestScore = -1f
    var rSum = 0L
    var gSum = 0L
    var bSum = 0L
    var count = 0
    for (y in startRow until endRow) {
        val rowOffset = y * width
        for (x in 0 until width) {
            val argb = pixels[rowOffset + x]
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            rSum += r
            gSum += g
            bSum += b
            count++
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val sat = if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC.toFloat()
            val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val score = sat * 2f + (if (lum in 0.12f..0.85f) 0.5f else 0.1f)
            if (score > bestScore) {
                bestScore = score
                bestColor = argb or (0xFF shl 24)
            }
        }
    }
    if (count == 0) return DEFAULT_DARK_ARGB
    if (bestScore < 0.25f) {
        val r = (rSum / count).toInt().coerceIn(0, 255)
        val g = (gSum / count).toInt().coerceIn(0, 255)
        val b = (bSum / count).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    return bestColor
}

/**
 * Periodically samples the active [TextureView] or [SurfaceView] inside the current window to
 * drive real-time YouTube-style Ambient Mode color transitions while playing.
 */
@Composable
fun LiveVideoAmbientEffect(
    enabled: Boolean,
    isPlaying: Boolean,
    onSample: (topArgb: Int, bottomArgb: Int) -> Unit,
) {
    val rootView = LocalView.current
    LaunchedEffect(enabled, isPlaying, rootView) {
        if (!enabled || !isPlaying) return@LaunchedEffect
        val handler = Handler(Looper.getMainLooper())
        val pixels = IntArray(SAMPLE_W * SAMPLE_H)
        val reusable = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
        try {
            while (true) {
                delay(550)
                val target = findVideoSurface(rootView.rootView) ?: continue
                when (target) {
                    is TextureView -> if (target.isAvailable) {
                        val bmp = target.getBitmap(SAMPLE_W, SAMPLE_H)
                        if (bmp != null) {
                            bmp.getPixels(pixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
                            bmp.recycle()
                            val p = extractAmbientPalette(pixels, SAMPLE_W, SAMPLE_H)
                            onSample(p.topArgb, p.bottomArgb)
                        }
                    }
                    is SurfaceView -> if (target.holder.surface?.isValid == true) {
                        runCatching {
                            PixelCopy.request(
                                target,
                                reusable,
                                { code ->
                                    if (code == PixelCopy.SUCCESS) {
                                        reusable.getPixels(pixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
                                        val p = extractAmbientPalette(pixels, SAMPLE_W, SAMPLE_H)
                                        onSample(p.topArgb, p.bottomArgb)
                                    }
                                },
                                handler,
                            )
                        }
                    }
                }
            }
        } finally {
            reusable.recycle()
        }
    }
}

private fun findVideoSurface(view: View?): View? {
    if (view == null) return null
    if (view is TextureView || view is SurfaceView) {
        if (view.isAttachedToWindow && view.width > 0 && view.height > 0) return view
    }
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            val found = findVideoSurface(view.getChildAt(i))
            if (found != null) return found
        }
    }
    return null
}

/** YouTube-style smoothly animated ambient glow behind the video stage. */
@Composable
fun VideoAmbientGlow(
    topColor: Color,
    bottomColor: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val animTop by animateColorAsState(targetValue = topColor.copy(alpha = 0.65f), animationSpec = tween(750), label = "ambTop")
    val animBottom by animateColorAsState(targetValue = bottomColor.copy(alpha = 0.55f), animationSpec = tween(750), label = "ambBot")
    Box(
        modifier = modifier
            .fillMaxSize()
            .blur(48.dp)
            .background(
                Brush.verticalGradient(
                    0f to animTop,
                    0.5f to Color.Transparent,
                    1f to animBottom,
                ),
            ),
    )
}
