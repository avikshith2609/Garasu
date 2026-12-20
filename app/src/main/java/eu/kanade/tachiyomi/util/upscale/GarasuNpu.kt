package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import logcat.LogPriority
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.security.MessageDigest

// KMK -->
/**
 * Garasu: upscales pages on the NPU (MediaTek's, through Google's LiteRT and NeuroPilot) or, as a fallback, the GPU
 * (LiteRT's GPU accelerator: OpenCL, or OpenGL), with the LiteRT models the CI makes (tools/npu): Real-ESRGAN's
 * anime video model and Anime4K's CNN x2 UL. The native side (npu_runner.cpp) runs only on the accelerator asked
 * for: a model it can't take whole isn't run, and [lastError] says why.
 *
 * The first time a model is used it's compiled for the accelerator (this can take a while); the result is cached.
 */
object GarasuNpu {

    /**
     * A model, the size of the tiles it takes, and the size of its integer values ([bits]: 8 or 16, with 8-bit
     * weights; 0 when it's in floats, 16-bit on the NPU).
     */
    enum class Model(val key: String, val tile: Int, val bits: Int = 0) {
        RealEsrgan("realesrgan-x2", 256),

        /** The same network in 420 px tiles: two cover an 800 px wide page exactly. */
        RealEsrgan420("realesrgan-x2-420", 420),

        /** 420 px tiles in 8 bits: several times faster on the NPU, less exact. */
        RealEsrgan420Int8("realesrgan-x2-420-int8", 420, bits = 8),

        /** 420 px tiles with 8-bit weights and 16-bit values: between the two. */
        RealEsrgan420Int16("realesrgan-x2-420-int16", 420, bits = 16),
        Anime4K("anime4k-upscale-ul", 256),
        Anime4KDenoise("anime4k-denoise-ul", 256),
    }

    /** Where a model runs; [tag] names it in files (a page's note of where it was upscaled, a chapter's marker). */
    enum class Accelerator(val tag: String) { Npu("npu"), Gpu("gpu") }

    /** Tiles per native call: the NPU runs one while the next is copied in and the last copied out. */
    private const val BATCH = 8

    /** Where the time went: [tiles] run, and per tile, milliseconds on the NPU and copying pixels in and out. */
    data class Timings(
        val tiles: Long,
        val npuMillis: Double,
        val copyMillis: Double,
        /** Tiles of one flat colour, written without the accelerator. */
        val skipped: Long = 0,
    )

    private data class Info(val file: String, val sha256: String, val padding: Int)

    private const val ASSETS = "npu"

    /** Why the NPU couldn't be used, or null. */
    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var loaded: Model? = null

    @Volatile
    private var loadedOn: Accelerator? = null

    /** LiteRT's GPU accelerator libraries (from the litert-gpu package), any of which it can load. */
    private val GPU_LIBRARIES = listOf(
        "libLiteRtClGlAccelerator.so",
        "libLiteRtOpenClAccelerator.so",
        "libLiteRtGpuAccelerator.so",
    )

    /** An arm64 device with LiteRT's GPU accelerator in this build. */
    fun hasGpu(context: Context): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
        GPU_LIBRARIES.any { File(context.applicationInfo.nativeLibraryDir, it).isFile }

    @Volatile
    private var padding = 0

    /** Model files whose SHA-256 was checked in this run of the app. */
    private val verified = mutableSetOf<String>()

    /** An arm64 MediaTek device on Android 12+ (what LiteRT's MediaTek NPU runtime needs). */
    fun isSupportedDevice(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
        (
            Build.SOC_MANUFACTURER.contains("mediatek", ignoreCase = true) ||
                Build.HARDWARE.startsWith("mt", ignoreCase = true)
            )

    private fun info(context: Context, model: Model): Info? = try {
        val manifest = JSONObject(context.assets.open("$ASSETS/manifest.json").bufferedReader().use { it.readText() })
        manifest.optJSONObject(model.key)?.let {
            Info(it.getString("file"), it.getString("sha256"), it.getInt("padding"))
        }
    } catch (e: Exception) {
        null
    }

    /** Whether this build carries [model] for the NPU. */
    fun hasModel(context: Context, model: Model): Boolean = info(context, model) != null

    /**
     * Gets [model] ready on [accelerator]: copies it out of the app the first time, compiles it for it (cached)
     * and loads it. Null when ready, otherwise why it can't run. Slow the first time: call off the main thread.
     */
    @Synchronized
    fun prepare(context: Context, model: Model, accelerator: Accelerator = Accelerator.Npu): String? {
        if (loaded == model && loadedOn == accelerator) return null
        loaded = null
        loadedOn = null
        val gpu = accelerator == Accelerator.Gpu
        val error = try {
            when {
                gpu && !hasGpu(context) -> "This build has no GPU accelerator for this device"
                !gpu && !isSupportedDevice() -> "This device has no MediaTek NPU that LiteRT supports"
                !GarasuUpscaler.hasLibrary(context) -> "This build doesn't have the upscaler for this device"
                else -> {
                    val info = info(context, model) ?: return "This build doesn't include the NPU model".also {
                        lastError = it
                    }
                    val directory = File(context.noBackupFilesDir, "npu/${model.key}/${info.sha256.take(16)}")
                    if (!directory.isDirectory && !directory.mkdirs()) error("Can't make the model folder")
                    val file = File(directory, "model.tflite")
                    // (checked once a run of the app: the 16-bit and 8-bit models take turns, often)
                    if (file.path !in verified && (!file.isFile || sha256(file) != info.sha256)) {
                        val partial = File(directory, "model.tflite.partial")
                        context.assets.open("$ASSETS/${info.file}").use { input ->
                            partial.outputStream().use { input.copyTo(it) }
                        }
                        check(sha256(partial) == info.sha256) { "The NPU model was damaged" }
                        file.delete()
                        check(partial.renameTo(file)) { "Can't save the NPU model" }
                    }
                    verified += file.path
                    // Models from older builds, and ones this build doesn't have
                    directory.parentFile?.listFiles()?.filter { it != directory }?.forEach { it.deleteRecursively() }
                    val known = Model.entries.map { it.key }.toSet()
                    File(context.noBackupFilesDir, "npu").listFiles()?.filter { it.name !in known }
                        ?.forEach { it.deleteRecursively() }
                    // Two models stay loaded at once (see nativeLoad), in one LiteRT environment with one compiler
                    // cache for all of them; each model's own cache folder (older builds) isn't used any more
                    File(directory, "compiled").deleteRecursively()
                    File(directory, "compiled-gpu").deleteRecursively()
                    val cache = File(context.noBackupFilesDir, "npu-compiled")
                    cache.mkdirs()
                    padding = info.padding
                    GarasuUpscaler.noted(context, if (gpu) "setting up the GPU" else "setting up the NPU") {
                        nativeLoad(
                            file.absolutePath,
                            cache.absolutePath,
                            context.applicationInfo.nativeLibraryDir,
                            gpu,
                        )
                    }.ifEmpty { null }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Garasu: the ${accelerator.name} couldn't take ${model.key}" }
            e.message ?: e.javaClass.simpleName
        }
        lastError = error
        if (error == null) {
            loaded = model
            loadedOn = accelerator
        }
        return error
    }

    fun loadedModel(): Model? = loaded

    /** The loaded model's tile size in pixels, or 0. */
    fun tileSize(): Int = if (loaded == null) 0 else nativeTileSize()

    /** Where the time went in the tiles run since the last call (which this resets). */
    fun takeTimings(): Timings {
        val values = nativeTimings()
        val tiles = values.getOrElse(0) { 0L }
        val skipped = values.getOrElse(4) { 0L }
        if (tiles <= 0L) return Timings(0, 0.0, 0.0, skipped)
        val perTile = { nanos: Long -> nanos / 1e6 / tiles }
        return Timings(tiles, perTile(values[2]), perTile(values[1] + values[3]), skipped)
    }

    /**
     * [source] at twice its size, a few tiles at a time, calling [beforeTile] before each few (it can wait, or throw
     * to stop); null if it couldn't be done. Call [prepare] first, off the main thread.
     */
    suspend fun upscale2x(source: Bitmap, beforeTile: suspend () -> Unit = {}): Bitmap? {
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
            val tiles = nativeTileCount(input.width, input.height, padding)
            if (tiles <= 0) return null
            // The 8-bit model's grain in gradients and soft shading is smoothed away as its tiles are read
            val smooth = loaded?.bits == 8
            for (first in 0 until tiles step BATCH) {
                beforeTile()
                val result = nativeUpscaleTiles(input, output, first, BATCH, padding, smooth)
                if (result != 0) {
                    logcat(LogPriority.ERROR) { "Garasu: the NPU failed ($result) on tiles from $first" }
                    return null
                }
            }
            done = true
            return output
        } finally {
            if (input !== source) input.recycle()
            if (!done) output?.recycle()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private external fun nativeLoad(model: String, cache: String, libraries: String, useGpu: Boolean): String
    private external fun nativeTileSize(): Int
    private external fun nativeTimings(): LongArray
    private external fun nativeTileCount(width: Int, height: Int, padding: Int): Int
    private external fun nativeUpscaleTiles(
        source: Bitmap,
        destination: Bitmap,
        firstTile: Int,
        count: Int,
        padding: Int,
        smooth: Boolean,
    ): Int
}
// KMK <--
