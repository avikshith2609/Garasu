package eu.kanade.tachiyomi.util.waifu2x

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Process
import android.os.SystemClock
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.mediatek.MediaTekNpu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import okio.source
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

// KMK -->
/**
 * Garasu's AI sharpening of pages: Real-CUGAN 2x (conservative) on the GPU or the MediaTek NPU, or
 * Anime4K line restore on the GPU.
 *
 * Pages are sharpened ahead of time ([GarasuSharpener]: downloaded chapters, after they download or when
 * they're opened) and kept on the device; the reader only shows them ([cached]), so nothing is made or
 * swapped while scrolling.
 *
 * Every result is checked against the original page before it's kept: a page that came out broken (as
 * some GPUs do with the faster set-ups) is thrown away, Real-CUGAN is tried again with a safer GPU
 * set-up, and if none works the original stays.
 *
 * "Keep original colours" takes only the brightness (the lines and their edges) from the AI and keeps
 * the page's own colours, so colours can't shift.
 */
object GarasuUpscaler {

    const val MODEL_REAL_CUGAN = 0
    const val MODEL_ANIME4K = 1

    const val PROCESSOR_GPU = 0
    const val PROCESSOR_NPU = 1

    /** Storage choices for the sharpened pages, in GB. */
    val STORAGE_LIMITS_GB = listOf(1, 3, 10)

    /** Larger pages are already sharp enough, and would take too long and too much memory. */
    private const val MAX_INPUT_PIXELS = 12_000_000L
    private const val MAX_OUTPUT_PIXELS = 40_000_000L
    private const val JPEG_QUALITY = 92
    private const val STORAGE_VERSION = "2"

    /** Marks a page that can't be sharpened (too large, or every try came out wrong), so it's left alone. */
    private const val SKIP_SUFFIX = ".skip"

    /** GPU set-ups for Real-CUGAN, in the order they're tried. */
    private val GPU_MODES = listOf(Waifu2x.GPU_FP16, Waifu2x.GPU_FP32, Waifu2x.GPU_PLAIN)

    /** After this many NPU pages in a row came out wrong, the NPU is turned away until a retry. */
    private const val NPU_WRONG_LIMIT = 3

    enum class Outcome { Ready, Made, TooLarge, LooksWrong, Failed }

    data class Result(val outcome: Outcome, val millis: Long = 0, val onNpu: Boolean = false)

    private data class Settings(val model: Int, val keepColors: Boolean, val useNpu: Boolean)

    private val preferences: ReaderPreferences by injectLazy()

    /**
     * One thread for all native work, a little below normal priority so the reader stays first: the models
     * and Anime4K's GL context live on it.
     */
    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 4)
                runnable.run()
            },
            "GarasuUpscaler",
        )
    }.asCoroutineDispatcher()

    private val writes = AtomicInteger(0)

    @Volatile
    private var npuWrongInARow = 0

    @Volatile
    private var oldCacheCleared = false

    /** Whether this device can run it (arm64 builds with the native upscaler). */
    val isSupported: Boolean
        get() = Waifu2x.isAvailable

    /** The setting first: the native library is loaded only when sharpening is on. */
    fun isEnabled(): Boolean = preferences.garasuUpscale.get() && isSupported

    /** Whether the native upscaler has been used in this session (so the reader's scrolling matters to it). */
    @Volatile
    var isInUse = false
        private set

    private fun settings(): Settings {
        val model = preferences.garasuUpscaleModel.get()
        // The NPU runs Real-CUGAN only, on MediaTek devices
        val useNpu = model == MODEL_REAL_CUGAN &&
            preferences.garasuUpscaleProcessor.get() == PROCESSOR_NPU &&
            MediaTekNpu.isDeviceSupported()
        return Settings(model, preferences.garasuUpscaleKeepColors.get(), useNpu)
    }

    /** The page as the reader shows it: its sharpened version if it was made ahead of time, else null. */
    suspend fun cached(context: Context, imageBytes: ByteArray): BufferedSource? = withContext(Dispatchers.IO) {
        if (!isEnabled()) return@withContext null
        val file = file(context, imageBytes, settings())
        if (!file.isFile) return@withContext null
        try {
            file.setLastModified(System.currentTimeMillis())
            Buffer().also { buffer -> file.source().use { buffer.writeAll(it) } }
        } catch (_: Exception) {
            null
        }
    }

    /** Whether the page needs nothing more: it's sharpened, or it can't be. */
    fun isDone(context: Context, imageBytes: ByteArray): Boolean {
        val file = file(context, imageBytes, settings())
        return file.isFile || File(file.path + SKIP_SUFFIX).isFile
    }

    /** Loads the chosen model, so a chapter isn't started when it can't run (the NPU failed, say). */
    suspend fun prepareModel(context: Context): Boolean = withContext(dispatcher) {
        isInUse = true
        val settings = settings()
        when {
            settings.model == MODEL_ANIME4K -> Waifu2x.ensureAnime4K(context)
            settings.useNpu -> Waifu2x.ensureRealCugan(context, useNpu = true)
            else -> Waifu2x.ensureRealCugan(context, gpuMode = storedGpuMode())
        }
    }

    /** Sharpens the page now and keeps it, unless that's already done. */
    suspend fun sharpen(context: Context, imageBytes: ByteArray): Result {
        val settings = settings()
        val file = file(context, imageBytes, settings)
        val skip = File(file.path + SKIP_SUFFIX)
        if (file.isFile || skip.isFile) return Result(Outcome.Ready)
        return withContext(dispatcher) {
            // Made while this one was waiting
            if (file.isFile || skip.isFile) return@withContext Result(Outcome.Ready)
            ensureActive()
            val start = SystemClock.elapsedRealtime()
            val outcome = make(context, imageBytes, settings, file)
            if (outcome == Outcome.TooLarge || outcome == Outcome.LooksWrong) {
                try {
                    skip.createNewFile()
                } catch (_: Exception) {
                }
            }
            Result(outcome, SystemClock.elapsedRealtime() - start, settings.useNpu)
        }
    }

    /** How much space the sharpened pages take. */
    fun storageBytes(context: Context): Long = storageDir(context).listFiles()?.sumOf { it.length() } ?: 0L

    /** Deletes the sharpened pages. */
    fun clearStorage(context: Context) {
        storageDir(context).listFiles()?.forEach { it.delete() }
    }

    private fun make(context: Context, imageBytes: ByteArray, settings: Settings, file: File): Outcome {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
        val inputPixels = bounds.outWidth.toLong() * bounds.outHeight
        val scale = if (settings.model == MODEL_ANIME4K) 1 else 2
        if (inputPixels <= 0) return Outcome.Failed
        if (inputPixels > MAX_INPUT_PIXELS || inputPixels * scale * scale > MAX_OUTPUT_PIXELS) {
            return Outcome.TooLarge
        }

        var original: Bitmap? = null
        var result: Bitmap? = null
        try {
            original = BitmapFactory.decodeByteArray(
                imageBytes,
                0,
                imageBytes.size,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            ) ?: return Outcome.Failed

            var looksWrong = false
            result = when {
                settings.model == MODEL_ANIME4K -> {
                    if (!Waifu2x.ensureAnime4K(context)) return Outcome.Failed
                    Waifu2x.processAnime4K(original)?.let { checked(original, it) { looksWrong = true } }
                }
                settings.useNpu -> {
                    if (!Waifu2x.ensureRealCugan(context, useNpu = true)) return Outcome.Failed
                    val made = Waifu2x.processRealCugan(original)
                        ?.let { checked(original, it) { looksWrong = true } }
                    if (looksWrong) {
                        npuWrongInARow++
                        if (npuWrongInARow >= NPU_WRONG_LIMIT) {
                            MediaTekNpu.reportBroken("its pages came out wrong")
                        }
                    } else if (made != null) {
                        npuWrongInARow = 0
                    }
                    made
                }
                else -> sharpenOnGpu(context, original) { looksWrong = true }
            }
            if (result == null) return if (looksWrong) Outcome.LooksWrong else Outcome.Failed

            if (settings.keepColors) keepOriginalColors(original, result)

            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.outputStream().use { out ->
                if (original.hasAlpha()) {
                    result.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    result.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
            }
            if (!temp.renameTo(file)) {
                temp.delete()
                return Outcome.Failed
            }
            if (writes.incrementAndGet() % 10 == 0) trimStorage(file.parentFile!!)
            return Outcome.Made
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Out of memory included: the original page stays
            logcat(LogPriority.WARN, e) { "Garasu upscaler: couldn't sharpen a page" }
            return Outcome.Failed
        } finally {
            original?.recycle()
            result?.recycle()
        }
    }

    /**
     * Real-CUGAN on the GPU, starting from the set-up that worked last; when a page comes out wrong, the
     * next, safer set-up is tried, and the one that works is kept for the following pages.
     */
    private fun sharpenOnGpu(context: Context, original: Bitmap, onWrong: () -> Unit): Bitmap? {
        val stored = storedGpuMode()
        for (mode in GPU_MODES.dropWhile { it != stored }) {
            if (!Waifu2x.ensureRealCugan(context, gpuMode = mode)) continue
            val made = Waifu2x.processRealCugan(original) ?: continue
            val kept = checked(original, made, onWrong)
            if (kept != null) {
                if (mode != stored) {
                    logcat(LogPriority.INFO) { "Garasu upscaler: GPU set-up $mode gives right pages on this device" }
                    preferences.garasuUpscaleGpuMode.set(mode)
                }
                return kept
            }
            logcat(LogPriority.WARN) { "Garasu upscaler: GPU set-up $mode gave a broken page" }
        }
        return null
    }

    private fun storedGpuMode(): Int = preferences.garasuUpscaleGpuMode.get().takeIf { it in GPU_MODES }
        ?: GPU_MODES.first()

    /** [result] if it looks like the original page, else null ([result] is then recycled). */
    private inline fun checked(original: Bitmap, result: Bitmap, onWrong: () -> Unit): Bitmap? {
        if (looksRight(original, result)) return result
        result.recycle()
        onWrong()
        return null
    }

    /**
     * Whether the sharpened page still looks like the original: scaled back to the original's size, its
     * fine detail (how much neighbouring pixels differ) and brightness must be close to the original's.
     * Sharpening changes both only a little; a broken result (striped or noisy) changes them a lot.
     */
    private fun looksRight(original: Bitmap, result: Bitmap): Boolean {
        val width = original.width
        val height = original.height
        if (width < 2 || height < 2) return true
        val small = if (result.width == width && result.height == height) {
            result
        } else {
            Bitmap.createScaledBitmap(result, width, height, true)
        }
        try {
            val originalRow = IntArray(width)
            val originalNext = IntArray(width)
            val resultRow = IntArray(width)
            val resultNext = IntArray(width)
            var originalDetail = 0L
            var resultDetail = 0L
            var difference = 0L
            var samples = 0L
            var y = 0
            while (y < height - 1) {
                original.getPixels(originalRow, 0, width, 0, y, width, 1)
                original.getPixels(originalNext, 0, width, 0, y + 1, width, 1)
                small.getPixels(resultRow, 0, width, 0, y, width, 1)
                small.getPixels(resultNext, 0, width, 0, y + 1, width, 1)
                var x = 0
                while (x < width - 1) {
                    val o = luma(originalRow[x])
                    val r = luma(resultRow[x])
                    originalDetail += abs(o - luma(originalRow[x + 1])) + abs(o - luma(originalNext[x]))
                    resultDetail += abs(r - luma(resultRow[x + 1])) + abs(r - luma(resultNext[x]))
                    difference += abs(o - r)
                    samples++
                    x += 2
                }
                y += 3
            }
            if (samples == 0L) return true
            val originalAverage = originalDetail.toDouble() / samples
            val resultAverage = resultDetail.toDouble() / samples
            val differenceAverage = difference.toDouble() / samples
            val right = resultAverage <= originalAverage * 2.0 + 3.0 && differenceAverage <= 40.0
            if (!right) {
                logcat(LogPriority.WARN) {
                    "Garasu upscaler: result rejected (detail %.1f vs %.1f, difference %.1f)"
                        .format(resultAverage, originalAverage, differenceAverage)
                }
            }
            return right
        } finally {
            if (small !== result) small.recycle()
        }
    }

    private fun luma(color: Int): Int =
        (77 * ((color shr 16) and 0xFF) + 150 * ((color shr 8) and 0xFF) + 29 * (color and 0xFF)) shr 8

    /**
     * Puts the original colours back on the sharpened image: each pixel keeps the brightness the AI gave
     * it, and takes its colour (how far red, green and blue sit from that brightness) from the original,
     * scaled to size. [result] is changed in place.
     */
    private fun keepOriginalColors(original: Bitmap, result: Bitmap) {
        if (!result.isMutable) return
        val width = result.width
        val height = result.height
        val base = if (original.width == width && original.height == height) {
            original
        } else {
            Bitmap.createScaledBitmap(original, width, height, true)
        }
        try {
            val sharp = IntArray(width)
            val color = IntArray(width)
            for (y in 0 until height) {
                result.getPixels(sharp, 0, width, 0, y, width, 1)
                base.getPixels(color, 0, width, 0, y, width, 1)
                for (x in 0 until width) {
                    val c = color[x]
                    val cr = (c shr 16) and 0xFF
                    val cg = (c shr 8) and 0xFF
                    val cb = c and 0xFF
                    val delta = luma(sharp[x]) - ((77 * cr + 150 * cg + 29 * cb) shr 8)
                    sharp[x] = (c and -0x1000000) or
                        ((cr + delta).coerceIn(0, 255) shl 16) or
                        ((cg + delta).coerceIn(0, 255) shl 8) or
                        (cb + delta).coerceIn(0, 255)
                }
                result.setPixels(sharp, 0, width, 0, y, width, 1)
            }
        } finally {
            if (base !== original) base.recycle()
        }
    }

    /** Sharpened pages live with the app's own files (not its cache), so the system doesn't clear them. */
    private fun storageDir(context: Context): File {
        if (!oldCacheCleared) {
            // The first version kept them in the cache
            File(context.cacheDir, "garasu_upscaled").deleteRecursively()
            oldCacheCleared = true
        }
        return File(context.noBackupFilesDir, "garasu_sharpened").apply { mkdirs() }
    }

    private fun file(context: Context, imageBytes: ByteArray, settings: Settings): File {
        val digest = MessageDigest.getInstance("MD5").digest(imageBytes)
        val hash = digest.joinToString("") { "%02x".format(it) }
        val name = "$hash-m${settings.model}-c${if (settings.keepColors) 1 else 0}" +
            "-p${if (settings.useNpu) 1 else 0}-v$STORAGE_VERSION"
        return File(storageDir(context), name)
    }

    /** Keeps the sharpened pages under the chosen size, the ones seen longest ago going first. */
    private fun trimStorage(dir: File) {
        val limit = preferences.garasuUpscaleStorageGb.get().coerceAtLeast(1) * 1024L * 1024 * 1024
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= limit) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= limit * 9 / 10) break
            total -= file.length()
            file.delete()
        }
    }
}
// KMK <--
