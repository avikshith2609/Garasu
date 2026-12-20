package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.graphics.Bitmap
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

// KMK -->
private val ANIME4K_SIZES = listOf("UL", "VL", "L")

/**
 * Garasu: doubles a page with Anime4K's CNN x2 upscaling shader (MIT), run with OpenGL ES 3 by the native
 * library (anime4k_gl.cpp). It's a small network made for real-time video, so a whole page takes a fraction of
 * a second instead of the many seconds Real-ESRGAN takes, with far less power and memory.
 *
 * The page goes through in bands of [BAND] rows (each seeing [MARGIN] rows more on either side), so a caller
 * can pause between bands, for example to leave the GPU to the reader while it scrolls.
 */
object GarasuAnime4K {

    /**
     * The shaders of each kind, largest (best) first: a GPU that can't run one (too many textures in a pass) gets
     * the next.
     */
    enum class Variant(val assets: List<String>) {
        /** Upscaling alone: sharpest lines. */
        Upscale(ANIME4K_SIZES.map { "anime4k/Anime4K_Upscale_CNN_x2_$it.glsl" }),

        /** Upscaling that also cleans up compression noise. */
        Denoise(ANIME4K_SIZES.map { "anime4k/Anime4K_Upscale_Denoise_CNN_x2_$it.glsl" }),
    }

    private const val BAND = 256
    private const val MARGIN = 24

    @Volatile
    private var loaded: Variant? = null

    @Volatile
    private var failed = false

    /** Whether this build has the shaders and the native library for this device. */
    fun isAvailable(context: Context): Boolean {
        if (failed || !GarasuUpscaler.hasLibrary(context)) return false
        return try {
            context.assets.open(Variant.Upscale.assets.last()).close()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Compiles [variant]'s shader (once); false if it can't run here. */
    @Synchronized
    fun prepare(context: Context, variant: Variant): Boolean {
        if (loaded == variant) return true
        if (!isAvailable(context)) return false
        loaded = null
        for (asset in variant.assets) {
            val source = try {
                context.assets.open(asset).bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                continue
            }
            val ok = try {
                GarasuUpscaler.noted(context, "setting up Anime4K") { nativeLoad(source) }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Garasu: Anime4K didn't load $asset" }
                false
            }
            if (ok) {
                logcat(LogPriority.INFO) { "Garasu: Anime4K ready with $asset" }
                loaded = variant
                return true
            }
        }
        failed = true
        return false
    }

    fun loadedVariant(): Variant? = loaded

    /**
     * [source] at twice its size, a band at a time, calling [beforeBand] before each one (it can wait, or throw to
     * stop); null if it couldn't be done. Call [prepare] first, off the main thread.
     */
    suspend fun upscale2x(source: Bitmap, beforeBand: suspend () -> Unit = {}): Bitmap? {
        if (loaded == null) return null
        val input = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        var output: Bitmap? = null
        var done = false
        try {
            output = Bitmap.createBitmap(input.width * 2, input.height * 2, Bitmap.Config.ARGB_8888)
            var y = 0
            while (y < input.height) {
                beforeBand()
                val end = minOf(input.height, y + BAND)
                val result = nativeUpscaleRows(input, output, y, end, MARGIN)
                if (result != 0) {
                    logcat(LogPriority.ERROR) { "Garasu: Anime4K failed ($result) at rows $y-$end" }
                    return null
                }
                y = end
            }
            done = true
            return output
        } finally {
            if (input !== source) input.recycle()
            if (!done) output?.recycle()
        }
    }

    private external fun nativeLoad(source: String): Boolean
    private external fun nativeUpscaleRows(source: Bitmap, destination: Bitmap, y0: Int, y1: Int, margin: Int): Int
}
// KMK <--
