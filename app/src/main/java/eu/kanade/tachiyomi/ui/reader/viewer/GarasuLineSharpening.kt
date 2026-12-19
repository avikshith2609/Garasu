package eu.kanade.tachiyomi.ui.reader.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// KMK -->
/**
 * Garasu: smooths and sharpens the lines of drawings while pages are drawn, on the GPU (Android 13+).
 *
 * Pages from most sources are narrower than a big screen, so they get stretched and their lines turn soft and
 * stair-stepped. Two small shader passes run over what the reader draws:
 * 1. Smoothing: along an edge, blend with the neighbours on that edge, which evens out the stair steps. Flat
 *    areas are left alone.
 * 2. Sharpening: push each pixel away from a slightly blurred copy (an unsharp mask), but never past its
 *    darkest and lightest neighbours, so edges get steeper without halos. Low-contrast areas (flat colour,
 *    compression noise) are left alone.
 *
 * Strength goes from 1 to 10. [autoStrength] picks one from how much a chapter's pages are stretched on screen
 * and whether they're heavily compressed.
 */
object GarasuLineSharpening {

    const val MIN_STRENGTH = 1
    const val MAX_STRENGTH = 10
    const val DEFAULT_STRENGTH = 5

    private const val SMOOTH_SHADER = """
        uniform shader content;
        uniform float2 size;

        float luma(float4 c) {
            return dot(c.rgb, float3(0.299, 0.587, 0.114));
        }

        half4 main(float2 p) {
            float2 edgeLo = float2(0.5);
            float2 edgeHi = size - float2(0.5);
            float4 m = float4(content.eval(p));
            float4 nw = float4(content.eval(clamp(p + float2(-1.0, -1.0), edgeLo, edgeHi)));
            float4 ne = float4(content.eval(clamp(p + float2(1.0, -1.0), edgeLo, edgeHi)));
            float4 sw = float4(content.eval(clamp(p + float2(-1.0, 1.0), edgeLo, edgeHi)));
            float4 se = float4(content.eval(clamp(p + float2(1.0, 1.0), edgeLo, edgeHi)));
            float lM = luma(m);
            float lNW = luma(nw);
            float lNE = luma(ne);
            float lSW = luma(sw);
            float lSE = luma(se);
            float lMin = min(lM, min(min(lNW, lNE), min(lSW, lSE)));
            float lMax = max(lM, max(max(lNW, lNE), max(lSW, lSE)));
            if (lMax - lMin < max(0.0312, lMax * 0.125)) {
                return half4(m);
            }
            float2 dir = float2(-((lNW + lNE) - (lSW + lSE)), (lNW + lSW) - (lNE + lSE));
            float dirReduce = max((lNW + lNE + lSW + lSE) * 0.03125, 0.0078125);
            float rcpMin = 1.0 / (min(abs(dir.x), abs(dir.y)) + dirReduce);
            dir = clamp(dir * rcpMin, -4.0, 4.0);
            float4 a = 0.5 * (float4(content.eval(clamp(p + dir * (1.0 / 3.0 - 0.5), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + dir * (2.0 / 3.0 - 0.5), edgeLo, edgeHi))));
            float4 b = a * 0.5 + 0.25 * (float4(content.eval(clamp(p - dir * 0.5, edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + dir * 0.5, edgeLo, edgeHi))));
            float lB = luma(b);
            if (lB < lMin || lB > lMax) {
                return half4(a);
            }
            return half4(b);
        }
    """

    private const val SHARPEN_SHADER = """
        uniform shader content;
        uniform float2 size;
        uniform float amount;
        uniform float radius;

        float luma(float4 c) {
            return dot(c.rgb, float3(0.299, 0.587, 0.114));
        }

        half4 main(float2 p) {
            float2 edgeLo = float2(0.5);
            float2 edgeHi = size - float2(0.5);
            float4 e = float4(content.eval(p));
            float4 n0 = float4(content.eval(clamp(p + float2(-1.0, -1.0), edgeLo, edgeHi)));
            float4 n1 = float4(content.eval(clamp(p + float2(0.0, -1.0), edgeLo, edgeHi)));
            float4 n2 = float4(content.eval(clamp(p + float2(1.0, -1.0), edgeLo, edgeHi)));
            float4 n3 = float4(content.eval(clamp(p + float2(-1.0, 0.0), edgeLo, edgeHi)));
            float4 n4 = float4(content.eval(clamp(p + float2(1.0, 0.0), edgeLo, edgeHi)));
            float4 n5 = float4(content.eval(clamp(p + float2(-1.0, 1.0), edgeLo, edgeHi)));
            float4 n6 = float4(content.eval(clamp(p + float2(0.0, 1.0), edgeLo, edgeHi)));
            float4 n7 = float4(content.eval(clamp(p + float2(1.0, 1.0), edgeLo, edgeHi)));
            float4 lo = min(min(min(n0, n1), min(n2, n3)), min(min(n4, n5), min(n6, n7)));
            float4 hi = max(max(max(n0, n1), max(n2, n3)), max(max(n4, n5), max(n6, n7)));
            lo = min(lo, e);
            hi = max(hi, e);
            float gate = smoothstep(0.03, 0.12, luma(hi) - luma(lo));
            if (gate <= 0.0) {
                return half4(e);
            }
            float r = radius;
            float4 crossSum = float4(content.eval(clamp(p + float2(0.0, -r), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(-r, 0.0), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(r, 0.0), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(0.0, r), edgeLo, edgeHi)));
            float4 cornerSum = float4(content.eval(clamp(p + float2(-r, -r), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(r, -r), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(-r, r), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + float2(r, r), edgeLo, edgeHi)));
            float4 blur = e * 0.25 + crossSum * 0.125 + cornerSum * 0.0625;
            float4 c = clamp(e + (e - blur) * (amount * gate), lo, hi);
            c.rgb = min(c.rgb, float3(c.a));
            return half4(c);
        }
    """

    /** The effect for the reader's page area, or null if the shaders can't be built on this device. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createEffect(strength: Int, width: Int, height: Int): RenderEffect? {
        return try {
            // Reads past the edges stay on the edge, so the page area's borders don't darken
            val smooth = RuntimeShader(SMOOTH_SHADER).apply {
                setFloatUniform("size", width.toFloat(), height.toFloat())
            }
            val sharpen = RuntimeShader(SHARPEN_SHADER).apply {
                setFloatUniform("size", width.toFloat(), height.toFloat())
                setFloatUniform("amount", strength.coerceIn(MIN_STRENGTH, MAX_STRENGTH) * 0.4f)
                // Pages on a big screen are drawn about twice their size, so their edges are a few pixels wide
                setFloatUniform("radius", 2f)
            }
            // Smoothing first, then sharpening
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(sharpen, "content"),
                RenderEffect.createRuntimeShaderEffect(smooth, "content"),
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Garasu: line sharpening unavailable" }
            null
        }
    }

    /** What [autoStrength] needs to know about a chapter's pages. */
    data class PageSample(val width: Int, val height: Int, val blocky: Boolean)

    /** Reads a page's size, and checks a band of it for JPEG blocks. Null if the page can't be read. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    suspend fun sample(page: ReaderPage): PageSample? = withIOContext {
        val open = page.stream ?: return@withIOContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return@withIOContext null
            val blocky = try {
                isBlocky(open, width, height)
            } catch (e: Exception) {
                false
            }
            PageSample(width, height, blocky)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't sample a page for line sharpening" }
            null
        }
    }

    /**
     * Picks a strength from how much the pages are stretched on screen ([stretch] = shown width / image width):
     * barely stretched pages need little, pages drawn at twice their size or more need a lot. Heavily compressed
     * pages get one step less, so their compression blocks aren't brought out.
     */
    fun autoStrength(stretch: Float, blocky: Boolean): Int {
        val base = when {
            stretch < 1.1f -> 2
            stretch < 1.4f -> 4
            stretch < 1.8f -> 5
            stretch < 2.3f -> 7
            else -> 8
        }
        return (if (blocky) base - 1 else base).coerceIn(MIN_STRENGTH, MAX_STRENGTH)
    }

    /**
     * JPEG works in 8×8 blocks; when it's squeezed hard, the jumps between neighbouring pixels are bigger at the
     * block borders than inside the blocks. Compares the two over a band from the middle of the page.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun isBlocky(open: () -> InputStream, width: Int, height: Int): Boolean {
        if (width < 64) return false
        val decoder = open().use { BitmapRegionDecoder.newInstance(it) } ?: return false
        try {
            val bandHeight = min(height, 512)
            val top = (height - bandHeight) / 2
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val band = decoder.decodeRegion(Rect(0, top, width, top + bandHeight), options) ?: return false
            try {
                val w = band.width
                val h = band.height
                val pixels = IntArray(w * h)
                band.getPixels(pixels, 0, w, 0, 0, w, h)
                var border = 0.0
                var borderCount = 0
                var inner = 0.0
                var innerCount = 0
                for (y in 0 until h step 2) {
                    val row = y * w
                    var previous = luma(pixels[row])
                    for (x in 1 until w) {
                        val current = luma(pixels[row + x])
                        val jump = abs(current - previous)
                        if (x % 8 == 0) {
                            border += jump
                            borderCount++
                        } else {
                            inner += jump
                            innerCount++
                        }
                        previous = current
                    }
                }
                if (borderCount == 0 || innerCount == 0) return false
                val innerAverage = max(inner / innerCount, 0.5)
                return (border / borderCount) / innerAverage > 1.25
            } finally {
                band.recycle()
            }
        } finally {
            decoder.recycle()
        }
    }

    private fun luma(color: Int): Double {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000.0
    }
}
// KMK <--
