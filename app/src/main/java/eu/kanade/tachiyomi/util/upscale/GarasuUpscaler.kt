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
 * GPU through Vulkan (ncnn), in the native library built from src/main/cpp.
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

    /** Null until a model is loaded; then whether it runs on the GPU. */
    @Volatile
    private var readyOnGpu: Boolean? = null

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

    /** Whether this build has the upscaler for this device (loads its library the first time). */
    @Synchronized
    fun isAvailable(context: Context): Boolean {
        if (Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a") return false
        try {
            context.assets.open(PARAM).close()
        } catch (e: Exception) {
            return false
        }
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
     * Loads the model, on the GPU if [useGpu] (and there is one) or on the CPU; false if it can't be loaded.
     * Slow the first time: call off the main thread.
     */
    @Synchronized
    fun prepare(context: Context, useGpu: Boolean = true): Boolean {
        if (readyOnGpu == useGpu) return true
        if (!isAvailable(context)) return false
        return try {
            val gpu = useGpu && noted(context, "setting up the GPU") { nativeCreateGpu() }
            val step = if (gpu) "loading the model on the GPU" else "loading the model on the CPU"
            val loaded = noted(context, step) { nativeLoadModel(context.assets, PARAM, MODEL, gpu) }
            readyOnGpu = if (loaded) useGpu else null
            loaded
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Garasu: couldn't load the upscaling model" }
            false
        }
    }

    /** The GPU's name, or "CPU". */
    fun device(): String = if (readyOnGpu != null) nativeDevice() else ""

    fun usesGpu(): Boolean = readyOnGpu != null && nativeUsesGpu()

    /** [source] at twice its size, or null if it couldn't be done. Call [prepare] first, off the main thread. */
    fun upscale2x(context: Context, source: Bitmap): Bitmap? {
        if (readyOnGpu == null) return null
        // The native code reads ARGB_8888 pixels (hardware bitmaps and other formats are copied first)
        val input = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val output = Bitmap.createBitmap(input.width * 2, input.height * 2, Bitmap.Config.ARGB_8888)
        val result = noted(context, "upscaling") { nativeUpscale(input, output, TILE) }
        if (input !== source) input.recycle()
        if (result != 0) {
            logcat(LogPriority.ERROR) { "Garasu: upscaling failed ($result)" }
            output.recycle()
            return null
        }
        return output
    }

    private external fun nativeCreateGpu(): Boolean
    private external fun nativeLoadModel(assets: AssetManager, param: String, model: String, useGpu: Boolean): Boolean
    private external fun nativeDevice(): String
    private external fun nativeUsesGpu(): Boolean
    private external fun nativeUpscale(source: Bitmap, destination: Bitmap, tileSize: Int): Int
}
// KMK <--
