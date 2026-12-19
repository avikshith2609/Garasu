package eu.kanade.tachiyomi.ui.reader.viewer

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.File

// KMK -->
/**
 * Garasu: cleans up the lines of drawings while pages are drawn, on the GPU (Android 13+).
 *
 * Pages from most sources are narrower than a big screen, so they get stretched: their lines turn stair-stepped
 * and soft. Up to two shader passes run over what the reader draws:
 * 1. Smoothing: on an edge, blend with the pixels a little way along the edge (never across it). Stair steps are
 *    bumps along the edge, so they even out while the edge stays where it is. Flat areas are left alone.
 * 2. Sharpening: push each pixel away from a slightly blurred copy (an unsharp mask), but never past its darkest
 *    and lightest neighbours, so edges get steeper without halos. Low-contrast areas (flat colour, compression
 *    noise) are left alone.
 *
 * Sharpening strength goes from 1 to 10. [autoStrength] picks one, and [smoothingReach] how far along an edge to
 * smooth, from how much a chapter's pages are stretched on screen.
 *
 * If the reader closes while the effect is being set up or first drawn, [crashedLastTime] says so the next time,
 * and the reader turns the effect off instead of closing again.
 */
object GarasuLineSharpening {

    const val MIN_STRENGTH = 1
    const val MAX_STRENGTH = 10
    const val DEFAULT_STRENGTH = 5

    private const val PENDING_FILE = "garasu_line_sharpening.pending"

    /** How far along an edge to smooth, in screen pixels, when the stretch isn't known yet. */
    const val DEFAULT_REACH = 3f

    private const val SMOOTH_SHADER = """
        uniform shader content;
        uniform float2 size;
        uniform float reach;

        float luma(float4 c) {
            return dot(c.rgb, float3(0.299, 0.587, 0.114));
        }

        half4 main(float2 p) {
            float2 edgeLo = float2(0.5);
            float2 edgeHi = size - float2(0.5);
            float4 c = float4(content.eval(p));
            float l00 = luma(float4(content.eval(clamp(p + float2(-1.0, -1.0), edgeLo, edgeHi))));
            float l10 = luma(float4(content.eval(clamp(p + float2(0.0, -1.0), edgeLo, edgeHi))));
            float l20 = luma(float4(content.eval(clamp(p + float2(1.0, -1.0), edgeLo, edgeHi))));
            float l01 = luma(float4(content.eval(clamp(p + float2(-1.0, 0.0), edgeLo, edgeHi))));
            float l21 = luma(float4(content.eval(clamp(p + float2(1.0, 0.0), edgeLo, edgeHi))));
            float l02 = luma(float4(content.eval(clamp(p + float2(-1.0, 1.0), edgeLo, edgeHi))));
            float l12 = luma(float4(content.eval(clamp(p + float2(0.0, 1.0), edgeLo, edgeHi))));
            float l22 = luma(float4(content.eval(clamp(p + float2(1.0, 1.0), edgeLo, edgeHi))));
            float sx = (l20 + 2.0 * l21 + l22) - (l00 + 2.0 * l01 + l02);
            float sy = (l02 + 2.0 * l12 + l22) - (l00 + 2.0 * l10 + l20);
            float len = sqrt(sx * sx + sy * sy);
            float g = smoothstep(0.16, 0.6, len);
            if (g <= 0.0) {
                return half4(c);
            }
            float2 t = float2(-sy, sx) / len;
            float4 along = float4(content.eval(clamp(p - t * reach, edgeLo, edgeHi)))
                + 2.0 * float4(content.eval(clamp(p - t * (reach * 0.5), edgeLo, edgeHi)))
                + 3.0 * c
                + 2.0 * float4(content.eval(clamp(p + t * (reach * 0.5), edgeLo, edgeHi)))
                + float4(content.eval(clamp(p + t * reach, edgeLo, edgeHi)));
            return half4(mix(c, along / 9.0, g));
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

    /**
     * The effect for a view of [width] × [height]: smoothing (if [smooth]) then sharpening at [strength] (0 for
     * none). Null if neither is wanted or the shaders can't be built on this device.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createEffect(smooth: Boolean, strength: Int, reach: Float, width: Int, height: Int): RenderEffect? {
        return try {
            // Reads past the edges stay on the edge, so the borders don't darken
            val smoothEffect = if (smooth) {
                val shader = RuntimeShader(SMOOTH_SHADER).apply {
                    setFloatUniform("size", width.toFloat(), height.toFloat())
                    setFloatUniform("reach", reach)
                }
                RenderEffect.createRuntimeShaderEffect(shader, "content")
            } else {
                null
            }
            val sharpenEffect = if (strength > 0) {
                val shader = RuntimeShader(SHARPEN_SHADER).apply {
                    setFloatUniform("size", width.toFloat(), height.toFloat())
                    setFloatUniform("amount", strength.coerceIn(MIN_STRENGTH, MAX_STRENGTH) * 0.4f)
                    // Pages on a big screen are drawn about twice their size, so their edges are a few pixels wide
                    setFloatUniform("radius", 2f)
                }
                RenderEffect.createRuntimeShaderEffect(shader, "content")
            } else {
                null
            }
            when {
                // Smoothing first, then sharpening
                smoothEffect != null && sharpenEffect != null ->
                    RenderEffect.createChainEffect(sharpenEffect, smoothEffect)
                else -> smoothEffect ?: sharpenEffect
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Garasu: line sharpening unavailable" }
            null
        }
    }

    /** A chapter's page size, for [autoStrength]. */
    data class PageSample(val width: Int, val height: Int)

    /** Reads a page's size from its header. Null if the page can't be read. */
    suspend fun sample(page: ReaderPage): PageSample? = withIOContext {
        val open = page.stream ?: return@withIOContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            PageSample(bounds.outWidth, bounds.outHeight).takeIf { it.width > 0 && it.height > 0 }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't read a page's size for line sharpening" }
            null
        }
    }

    /**
     * Picks a strength from how much the pages are stretched on screen ([stretch] = shown width / image width):
     * barely stretched pages need little, pages drawn at twice their size or more need a lot.
     */
    /** Smooths further along the edges of pages stretched more: their stair steps are longer. */
    fun smoothingReach(stretch: Float): Float = (stretch * 1.5f).coerceIn(1.5f, 3.5f)

    fun autoStrength(stretch: Float): Int {
        return when {
            stretch < 1.1f -> 2
            stretch < 1.4f -> 4
            stretch < 1.8f -> 5
            stretch < 2.3f -> 7
            else -> 8
        }
    }

    /** Notes that the effect is being set up, until [disarm]; written straight away so it survives a crash. */
    fun arm(context: Context) {
        try {
            File(context.filesDir, PENDING_FILE).writeText("drawing")
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e)
        }
    }

    fun disarm(context: Context) {
        File(context.filesDir, PENDING_FILE).delete()
    }

    /** True if the reader closed while the effect was being set up or first drawn; clears the note. */
    fun crashedLastTime(context: Context): Boolean {
        val file = File(context.filesDir, PENDING_FILE)
        return file.exists().also { if (it) file.delete() }
    }
}
// KMK <--
