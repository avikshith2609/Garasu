package eu.kanade.tachiyomi.util.waifu2x

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.mediatek.MediaTekNpu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.source
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
/**
 * Garasu's AI sharpening of reader pages: Real-CUGAN 2x (conservative) or Anime4K line restore, on the
 * GPU. A page shows as it is at once; its sharpened version replaces it when ready, and is kept in a
 * cache so it's made only once.
 *
 * "Keep original colours" takes only the brightness (the lines and their edges) from the AI and keeps
 * the page's own colours, so colours can't shift.
 */
object GarasuUpscaler {

    const val MODEL_REAL_CUGAN = 0
    const val MODEL_ANIME4K = 1

    const val PROCESSOR_GPU = 0
    const val PROCESSOR_NPU = 1

    /** Larger pages are already sharp enough, and would take too long and too much memory. */
    private const val MAX_INPUT_PIXELS = 12_000_000L
    private const val MAX_OUTPUT_PIXELS = 40_000_000L
    private const val CACHE_LIMIT_BYTES = 700L * 1024 * 1024
    private const val JPEG_QUALITY = 96
    private const val CACHE_VERSION = "1"

    private val preferences: ReaderPreferences by injectLazy()

    /** One thread for all native work: the models and Anime4K's GL context live on it. */
    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GarasuUpscaler").apply { priority = Thread.NORM_PRIORITY - 1 }
    }.asCoroutineDispatcher()

    private val writes = AtomicInteger(0)

    /** Whether this device can run it (arm64 builds with the native upscaler). */
    val isSupported: Boolean
        get() = Waifu2x.isAvailable

    fun isEnabled(): Boolean = isSupported && preferences.garasuUpscale.get()

    /**
     * The sharpened version of a page image, from the cache or made now, or null when there's none
     * (turned off, too large, not supported, or it failed): the original then stays.
     */
    suspend fun upscale(context: Context, imageBytes: ByteArray): BufferedSource? {
        if (!isEnabled()) return null
        val model = preferences.garasuUpscaleModel.get()
        val keepColors = preferences.garasuUpscaleKeepColors.get()
        // The NPU runs Real-CUGAN only, on MediaTek devices
        val useNpu = model == MODEL_REAL_CUGAN &&
            preferences.garasuUpscaleProcessor.get() == PROCESSOR_NPU &&
            MediaTekNpu.isDeviceSupported()
        val dir = cacheDir(context)
        val file = File(dir, cacheKey(imageBytes, model, keepColors, useNpu))

        val made = if (file.exists()) {
            file
        } else {
            withContext(dispatcher) {
                // Made while this one was waiting
                if (file.exists()) return@withContext file
                ensureActive()
                make(context, imageBytes, model, keepColors, useNpu, file)
            }
        } ?: return null

        made.setLastModified(System.currentTimeMillis())
        return try {
            Buffer().also { buffer -> made.source().buffer().use { buffer.writeAll(it) } }
        } catch (e: Exception) {
            null
        }
    }

    /** Clears the sharpened pages (the cache). */
    fun clearCache(context: Context) {
        cacheDir(context).listFiles()?.forEach { it.delete() }
    }

    @Suppress("LongParameterList")
    private fun make(
        context: Context,
        imageBytes: ByteArray,
        model: Int,
        keepColors: Boolean,
        useNpu: Boolean,
        file: File,
    ): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
        val inputPixels = bounds.outWidth.toLong() * bounds.outHeight
        val scale = if (model == MODEL_ANIME4K) 1 else 2
        if (inputPixels <= 0 || inputPixels > MAX_INPUT_PIXELS || inputPixels * scale * scale > MAX_OUTPUT_PIXELS) {
            return null
        }

        val ready = if (model == MODEL_ANIME4K) {
            Waifu2x.ensureAnime4K(context)
        } else {
            Waifu2x.ensureRealCugan(context, useNpu)
        }
        if (!ready) return null

        var original: Bitmap? = null
        var result: Bitmap? = null
        try {
            original = BitmapFactory.decodeByteArray(
                imageBytes,
                0,
                imageBytes.size,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            ) ?: return null

            result = if (model == MODEL_ANIME4K) {
                Waifu2x.processAnime4K(original)
            } else {
                Waifu2x.processRealCugan(original)
            } ?: return null

            if (keepColors) keepOriginalColors(original, result)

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
                return null
            }
            if (writes.incrementAndGet() % 20 == 0) trimCache(file.parentFile!!)
            return file
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Out of memory included: the original page stays
            logcat(LogPriority.WARN, e) { "Garasu upscaler: couldn't sharpen a page" }
            return null
        } finally {
            original?.recycle()
            result?.recycle()
        }
    }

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
                    val s = sharp[x]
                    val c = color[x]
                    val cr = (c shr 16) and 0xFF
                    val cg = (c shr 8) and 0xFF
                    val cb = c and 0xFF
                    val sharpLuma = (77 * ((s shr 16) and 0xFF) + 150 * ((s shr 8) and 0xFF) + 29 * (s and 0xFF)) shr 8
                    val colorLuma = (77 * cr + 150 * cg + 29 * cb) shr 8
                    val delta = sharpLuma - colorLuma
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

    private fun cacheDir(context: Context): File = File(context.cacheDir, "garasu_upscaled").apply { mkdirs() }

    private fun cacheKey(imageBytes: ByteArray, model: Int, keepColors: Boolean, npu: Boolean): String {
        val digest = MessageDigest.getInstance("MD5").digest(imageBytes)
        val hash = digest.joinToString("") { "%02x".format(it) }
        return "$hash-m$model-c${if (keepColors) 1 else 0}-p${if (npu) 1 else 0}-v$CACHE_VERSION"
    }

    /** Keeps the cache under its limit, the pages seen longest ago going first. */
    private fun trimCache(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= CACHE_LIMIT_BYTES) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= CACHE_LIMIT_BYTES * 8 / 10) break
            total -= file.length()
            file.delete()
        }
    }
}
// KMK <--
