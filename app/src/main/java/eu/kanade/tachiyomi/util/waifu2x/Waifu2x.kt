package eu.kanade.tachiyomi.util.waifu2x

import android.content.Context
import android.graphics.Bitmap
import eu.kanade.tachiyomi.util.mediatek.MediaTekNpu
import java.io.File

// KMK -->
/**
 * Garasu's bridge to the native image upscaler. Call it from one thread only (see [GarasuUpscaler]): the
 * Anime4K shaders keep a GL context on the thread that first runs them.
 *
 * The native image upscaler (src/main/cpp, from Mihon Upscale:
 * github.com/HaoweiLi97/mihon_img_upscale, Apache-2.0), with two models: Real-CUGAN 2x "conservative", on
 * the GPU (Vulkan) or the MediaTek NPU ([MediaTekNpu]), and Anime4K line restore, on the GPU.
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

    /**
     * Ways to run Real-CUGAN on the GPU, from fastest to safest: FP16 with fused pre/post shaders, FP32
     * with them, and the plain ncnn path (no fused shaders, FP32 on the GPU). Some GPUs give broken pages
     * with the faster ones; [GarasuUpscaler] checks each page and moves down the list.
     */
    const val GPU_FP16 = 0
    const val GPU_FP32 = 1
    const val GPU_PLAIN = 3

    private const val MODEL_CACHE_VERSION = "garasu-1"
    private const val REAL_CUGAN_CONSERVATIVE = 4
    private const val TILE_SIZE = 128

    private enum class Loaded { None, RealCugan, RealCuganNpu, Anime4K }

    private const val BACKEND_VULKAN = 0
    private const val BACKEND_MEDIATEK_NPU = 2

    /** Holds every page until a model is ready (nothing runs). */
    private const val BACKEND_NONE = 3

    @Volatile private var loaded = Loaded.None

    @Volatile private var loadedGpuMode = -1

    /**
     * Loads Real-CUGAN 2x conservative (once), on the GPU or, with [useNpu], on the MediaTek NPU. The NPU
     * is used only if it takes the whole model; otherwise this returns false (no switch to the GPU).
     */
    @Synchronized
    fun ensureRealCugan(context: Context, useNpu: Boolean = false, gpuMode: Int = GPU_FP16): Boolean {
        if (!isAvailable) return false
        val target = if (useNpu) Loaded.RealCuganNpu else Loaded.RealCugan
        if (loaded == target && (useNpu || loadedGpuMode == gpuMode)) return true
        // The NPU failed before: wait for a retry from the settings
        if (useNpu && MediaTekNpu.lastError != null) return false
        val modelDir = extractAssets(context, "realcugan-models") ?: return false
        // The GPU model also gives the native side the scale and the output handling the NPU path uses
        val ok = try {
            nativeInitRealCugan(
                modelDir,
                REAL_CUGAN_CONSERVATIVE,
                2,
                0,
                if (useNpu) GPU_FP16 else gpuMode,
                false,
                false,
            )
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            loaded = Loaded.None
            loadedGpuMode = -1
            return false
        }
        loadedGpuMode = if (useNpu) -1 else gpuMode
        nativeUpdatePerformanceConfig(0, TILE_SIZE)
        if (!useNpu) {
            nativeSetProcessingBackend(BACKEND_VULKAN)
            loaded = Loaded.RealCugan
            return true
        }
        nativeSetProcessingBackend(BACKEND_NONE)
        val npuReady = MediaTekNpu.initialize(context, MediaTekNpu.REAL_CUGAN_MODEL)
        nativeSetProcessingBackend(if (npuReady) BACKEND_MEDIATEK_NPU else BACKEND_NONE)
        loaded = if (npuReady) Loaded.RealCuganNpu else Loaded.None
        return npuReady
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
        loadedGpuMode = -1
        return ok
    }

    /** Upscales [input] (2x) with Real-CUGAN. Returns null on failure. */
    fun processRealCugan(input: Bitmap): Bitmap? {
        if ((loaded != Loaded.RealCugan && loaded != Loaded.RealCuganNpu) || input.isRecycled) return null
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

    /** While the reader scrolls, the GPU path waits between tiles so scrolling stays smooth. */
    fun setUiBusy(busy: Boolean) {
        if (isAvailable) {
            try {
                nativeSetUiBusy(busy)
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
    private external fun nativeSetProcessingBackend(backend: Int)
    private external fun nativeClearAbortProcessing()
    private external fun nativeSetUiBusy(busy: Boolean)
}
// KMK <--
