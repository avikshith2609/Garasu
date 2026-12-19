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

    private val libraryLoaded: Boolean by lazy {
        try {
            System.loadLibrary("garasu-upscale")
            true
        } catch (e: Throwable) {
            logcat(LogPriority.INFO) { "Garasu: no page upscaler in this build (${e.message})" }
            false
        }
    }

    @Volatile
    private var ready = false

    private const val PENDING_FILE = "garasu_upscale.pending"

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

    /** Notes [step] until [block] returns, so a crash in the native code can be reported the next time. */
    private inline fun <T> noted(context: Context, step: String, block: () -> T): T {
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

    /** Whether this build has the upscaler for this device. */
    fun isAvailable(context: Context): Boolean {
        if (Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a" || !libraryLoaded) return false
        return try {
            context.assets.open(PARAM).close()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Loads the model (once); false if it can't be loaded. Slow the first time: call off the main thread. */
    @Synchronized
    fun prepare(context: Context): Boolean {
        if (ready) return true
        if (!isAvailable(context)) return false
        ready = try {
            noted(context, "loading") { nativeInit(context.assets, PARAM, MODEL) }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Garasu: couldn't load the upscaling model" }
            false
        }
        return ready
    }

    /** The GPU's name, or "CPU" when there's no Vulkan. */
    fun device(): String = if (ready) nativeDevice() else ""

    fun usesGpu(): Boolean = ready && nativeUsesGpu()

    /** [source] at twice its size, or null if it couldn't be done. Call [prepare] first, off the main thread. */
    fun upscale2x(context: Context, source: Bitmap): Bitmap? {
        if (!ready) return null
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

    private external fun nativeInit(assets: AssetManager, param: String, model: String): Boolean
    private external fun nativeDevice(): String
    private external fun nativeUsesGpu(): Boolean
    private external fun nativeUpscale(source: Bitmap, destination: Bitmap, tileSize: Int): Int
}
// KMK <--
