package eu.kanade.tachiyomi.util.waifu2x

import android.content.Context
import android.graphics.Bitmap
import java.io.File

// KMK -->
/**
 * Garasu's bridge to the native image upscaler. Call it from one thread only (see [GarasuUpscaler]): the
 * Anime4K shaders keep a GL context on the thread that first runs them.
 *
 * The native image upscaler (src/main/cpp, from Mihon Upscale:
 * github.com/HaoweiLi97/mihon_img_upscale, Apache-2.0). GPU (Vulkan) only, with two models:
 * Real-CUGAN 2x "conservative" and Anime4K line restore.
 *
 * The class and method names must stay as they are: the native code is bound to them by name.
 */
object Waifu2x {

    /** Whether the native upscaler is in this build (arm64 devices) and loaded. */
    val isAvailable: Boolean = try {
        System.loadLibrary("waifu2x-jni")
        true
    } catch (_: Throwable) {
        false
    }

    private const val MODEL_CACHE_VERSION = "garasu-1"
    private const val REAL_CUGAN_CONSERVATIVE = 4
    private const val TILE_SIZE = 128

    private enum class Loaded { None, RealCugan, Anime4K }

    @Volatile private var loaded = Loaded.None

    /** Loads Real-CUGAN 2x conservative (once). */
    @Synchronized
    fun ensureRealCugan(context: Context): Boolean {
        if (!isAvailable) return false
        if (loaded == Loaded.RealCugan) return true
        val modelDir = extractAssets(context, "realcugan-models") ?: return false
        val ok = try {
            nativeInitRealCugan(
                modelDir,
                REAL_CUGAN_CONSERVATIVE,
                2,
                0,
                0,
                false,
                false,
            )
        } catch (_: Throwable) {
            false
        }
        if (ok) {
            nativeUpdatePerformanceConfig(0, TILE_SIZE)
            loaded = Loaded.RealCugan
        } else {
            loaded = Loaded.None
        }
        return ok
    }

    /** Loads Anime4K's line restore (same size, sharper lines) (once). */
    @Synchronized
    fun ensureAnime4K(context: Context): Boolean {
        if (!isAvailable) return false
        if (loaded == Loaded.Anime4K) return true
        val names = listOf("Anime4K_Clamp_Highlights.glsl", "Anime4K_Restore_CNN_VL.glsl")
        val shaders = try {
            names.map { name -> context.assets.open("anime4k/$name").bufferedReader().use { it.readText() } }
        } catch (_: Exception) {
            return false
        }
        val ok = try {
            nativeInitAnime4K(shaders.toTypedArray(), names.toTypedArray())
        } catch (_: Throwable) {
            false
        }
        loaded = if (ok) Loaded.Anime4K else Loaded.None
        return ok
    }

    /** Upscales [input] (2x) with Real-CUGAN. Returns null on failure. */
    fun processRealCugan(input: Bitmap): Bitmap? {
        if (loaded != Loaded.RealCugan || input.isRecycled) return null
        val argb = input.toArgb() ?: return null
        return try {
            nativeClearAbortProcessing()
            val result = nativeProcessRealCugan(argb, -1)
            if (result === argb) null else result
        } catch (_: Throwable) {
            null
        } finally {
            if (argb !== input) argb.recycle()
        }
    }

    /** Sharpens the lines of [input] with Anime4K (same size). Returns null on failure. */
    fun processAnime4K(input: Bitmap): Bitmap? {
        if (loaded != Loaded.Anime4K || input.isRecycled) return null
        // The shader works on its own mutable copy
        val argb = try {
            input.copy(Bitmap.Config.ARGB_8888, true)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            val result = nativeProcessAnime4K(argb)
            if (result === argb) null else result
        } catch (_: Throwable) {
            null
        } finally {
            argb.recycle()
        }
    }

    /** Stops the upscale that's running, if any (it returns null). */
    fun abort() {
        if (isAvailable) {
            try {
                nativeAbortProcessing()
            } catch (_: Throwable) {
            }
        }
    }

    private fun Bitmap.toArgb(): Bitmap? = if (config == Bitmap.Config.ARGB_8888) {
        this
    } else {
        try {
            copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            null
        }
    }

    /** The native code loads models from files: copies them out of the APK once. */
    private fun extractAssets(context: Context, assetPath: String): String? {
        return try {
            val dir = File(context.filesDir, "garasu-upscale/$assetPath").apply { mkdirs() }
            val versionFile = File(dir, ".version")
            val refresh = versionFile.takeIf { it.exists() }?.readText() != MODEL_CACHE_VERSION
            context.assets.list(assetPath).orEmpty().forEach { name ->
                val out = File(dir, name)
                if (refresh || !out.exists()) {
                    context.assets.open("$assetPath/$name").use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            if (refresh) versionFile.writeText(MODEL_CACHE_VERSION)
            dir.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("LongParameterList")
    private external fun nativeInitRealCugan(
        modelDir: String,
        noiseLevel: Int,
        scale: Int,
        tileSleepMs: Int,
        precision: Int,
        fp16Arithmetic: Boolean,
        isPro: Boolean,
    ): Boolean

    private external fun nativeProcessRealCugan(input: Bitmap, id: Int): Bitmap?
    private external fun nativeUpdatePerformanceConfig(tileSleepMs: Int, tileSize: Int)
    private external fun nativeInitAnime4K(shaders: Array<String>, names: Array<String>): Boolean
    private external fun nativeProcessAnime4K(input: Bitmap): Bitmap?
    private external fun nativeAbortProcessing()
    private external fun nativeClearAbortProcessing()
}
// KMK <--
