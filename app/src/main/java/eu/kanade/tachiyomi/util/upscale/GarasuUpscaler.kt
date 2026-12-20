package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.os.Build
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File

// KMK -->
/**
 * Garasu: doubles the size of a page image with Real-ESRGAN's anime video model (realesr-animevideov3), on the
 * GPU through Vulkan (ncnn) or on the CPU, in the native library built from src/main/cpp.
 *
 * Only arm64 builds made by the CI include the library and the model; elsewhere [isAvailable] is false.
 */
object GarasuUpscaler {

    private const val PARAM = "realesrgan/realesr-animevideov3-x2.param"
    private const val MODEL = "realesrgan/realesr-animevideov3-x2.bin"

    /** Input tile size in pixels; tiles overlap by 10 pixels, mirrored at the page edges. */
    private const val TILE = 192

    /** 0 until loaded, 1 if the library loaded, -1 if this build doesn't have it. */
    @Volatile
    private var library = 0

    /** The GPU with half-precision storage and full-precision maths: fastest. */
    const val MODE_GPU = 0

    /** The GPU at full precision, for GPUs that draw [MODE_GPU] wrong. */
    const val MODE_GPU_FULL = 1

    /** The CPU at full precision: slowest. */
    const val MODE_CPU = 2

    private const val PREFS = "garasu_upscaler"
    private const val PREF_MODE = "mode"

    /** Null until a model is loaded; then its MODE_*. */
    @Volatile
    private var readyMode: Int? = null

    @PublishedApi
    internal const val PENDING_FILE = "garasu_upscale.pending"

    /** A step of the upscaler that was under way when the app last closed (null if none); clears the note. */
    fun crashedLastTime(context: Context): String? {
        val file = File(context.filesDir, PENDING_FILE)
        if (!file.exists()) return null
        return try {
            file.readText().ifBlank { "?" }
        } catch (e: Exception) {
            "?"
        } finally {
            file.delete()
        }
    }

    /** Notes [step] until [block] returns, so a crash during it can be reported the next time. */
    inline fun <T> noted(context: Context, step: String, block: () -> T): T {
        val file = File(context.filesDir, PENDING_FILE)
        try {
            file.writeText(step)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e)
        }
        return try {
            block()
        } finally {
            file.delete()
        }
    }

    /** Whether this build has Real-ESRGAN for this device (loads the native library the first time). */
    @Synchronized
    fun isAvailable(context: Context): Boolean {
        try {
            context.assets.open(PARAM).close()
        } catch (e: Exception) {
            return false
        }
        return hasLibrary(context)
    }

    /** Whether the native library (Real-ESRGAN and Anime4K) loads on this device; loads it the first time. */
    @Synchronized
    fun hasLibrary(context: Context): Boolean {
        if (Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a") return false
        if (library == 0) {
            library = noted(context, "starting the upscaler") {
                try {
                    System.loadLibrary("garasu-upscale")
                    1
                } catch (e: Throwable) {
                    logcat(LogPriority.INFO) { "Garasu: no page upscaler in this build (${e.message})" }
                    -1
                }
            }
        }
        return library == 1
    }

    /**
     * Loads the model in [mode] (MODE_*; the GPU modes use the CPU if there's no GPU); false if it can't be loaded.
     * Slow the first time: call off the main thread.
     */
    @Synchronized
    fun prepare(context: Context, mode: Int): Boolean {
        if (readyMode == mode) return true
        if (!isAvailable(context)) return false
        return try {
            val gpu = mode != MODE_CPU && noted(context, "setting up the GPU") { nativeCreateGpu() }
            val actual = if (gpu) mode else MODE_CPU
            val step = when (actual) {
                MODE_GPU -> "loading the model on the GPU"
                MODE_GPU_FULL -> "loading the model on the GPU at full precision"
                else -> "loading the model on the CPU"
            }
            val loaded = noted(context, step) { nativeLoadModel(context.assets, PARAM, MODEL, actual) }
            readyMode = if (loaded) actual else null
            loaded
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Garasu: couldn't load the upscaling model" }
            false
        }
    }

    /** The MODE_* the model is loaded in, or null. */
    fun mode(): Int? = readyMode

    /** The GPU's name, or "CPU". */
    fun device(): String = if (readyMode != null) nativeDevice() else ""

    /** The set-up that last gave a good result on this device (MODE_GPU until one has). */
    fun savedMode(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(PREF_MODE, MODE_GPU)

    fun saveMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_MODE, mode).apply()
    }

    /**
     * Whether [upscaled] came out wrong for [original] (blocks, stripes or noise from a GPU that computes the model
     * wrongly). Each 2×2 block of a good result averages back to about the original pixel; a broken one has many
     * pixels far off. Samples every other row of [original].
     */
    fun looksBroken(original: Bitmap, upscaled: Bitmap): Boolean {
        val width = original.width
        val height = original.height
        if (upscaled.width != width * 2 || upscaled.height != height * 2) return true
        val row = IntArray(width)
        val top = IntArray(width * 2)
        val bottom = IntArray(width * 2)
        var checked = 0
        var far = 0
        for (y in 0 until height step 2) {
            original.getPixels(row, 0, width, 0, y, width, 1)
            upscaled.getPixels(top, 0, width * 2, 0, y * 2, width * 2, 1)
            upscaled.getPixels(bottom, 0, width * 2, 0, y * 2 + 1, width * 2, 1)
            for (x in 0 until width) {
                val a = top[x * 2]
                val b = top[x * 2 + 1]
                val c = bottom[x * 2]
                val d = bottom[x * 2 + 1]
                val source = row[x]
                val diff = maxOf(
                    channelDiff(a, b, c, d, source, 16),
                    channelDiff(a, b, c, d, source, 8),
                    channelDiff(a, b, c, d, source, 0),
                )
                checked++
                if (diff > 96) far++
            }
        }
        // A good result has almost no pixel this far off; the broken GPU result had about a third
        return checked > 0 && far * 100 > checked
    }

    /** How far the mean of one channel of [a] to [d] is from [source]'s. */
    private fun channelDiff(a: Int, b: Int, c: Int, d: Int, source: Int, shift: Int): Int {
        val sum = (a shr shift and 0xFF) + (b shr shift and 0xFF) + (c shr shift and 0xFF) + (d shr shift and 0xFF)
        val mean = sum / 4
        return kotlin.math.abs(mean - (source shr shift and 0xFF))
    }

    /** [source] at twice its size, or null if it couldn't be done. Call [prepare] first, off the main thread. */
    fun upscale2x(context: Context, source: Bitmap): Bitmap? {
        if (readyMode == null) return null
        // The native code reads ARGB_8888 pixels (hardware bitmaps and other formats are copied first)
        val input = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val output = Bitmap.createBitmap(input.width * 2, input.height * 2, Bitmap.Config.ARGB_8888)
        val result = noted(context, "upscaling") { nativeUpscale(input, output, TILE, 0, Int.MAX_VALUE) }
        if (input !== source) input.recycle()
        if (result != 0) {
            logcat(LogPriority.ERROR) { "Garasu: upscaling failed ($result)" }
            output.recycle()
            return null
        }
        return output
    }

    /**
     * [source] at twice its size, a tile at a time, calling [beforeTile] before each one (it can wait, or throw to
     * stop); null if it couldn't be done. Call [prepare] first, off the main thread.
     */
    suspend fun upscale2xInSteps(source: Bitmap, beforeTile: suspend () -> Unit): Bitmap? {
        if (readyMode == null) return null
        val input = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val output = Bitmap.createBitmap(input.width * 2, input.height * 2, Bitmap.Config.ARGB_8888)
        val tiles = ((input.width + TILE - 1) / TILE) * ((input.height + TILE - 1) / TILE)
        var done = false
        try {
            for (tile in 0 until tiles) {
                beforeTile()
                val result = nativeUpscale(input, output, TILE, tile, 1)
                if (result != 0) {
                    logcat(LogPriority.ERROR) { "Garasu: upscaling failed ($result)" }
                    return null
                }
            }
            done = true
            return output
        } finally {
            if (input !== source) input.recycle()
            if (!done) output.recycle()
        }
    }

    private external fun nativeCreateGpu(): Boolean
    private external fun nativeLoadModel(assets: AssetManager, param: String, model: String, mode: Int): Boolean
    private external fun nativeDevice(): String
    private external fun nativeUpscale(
        source: Bitmap,
        destination: Bitmap,
        tileSize: Int,
        firstTile: Int,
        tileCount: Int,
    ): Int
}
// KMK <--
