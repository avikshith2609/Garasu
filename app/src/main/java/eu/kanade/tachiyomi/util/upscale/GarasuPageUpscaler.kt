package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okio.Buffer
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

// KMK -->
/**
 * Garasu: turns one page image into its upscaled JPEG with [GarasuAnime4K], for the reader (pages just ahead of
 * the one being read), the downloader (each page as it arrives) and the background upscaler (older downloads,
 * while charging).
 *
 * One page at a time, so memory stays at about one page's worth: the reader's pages go first, and downloads and
 * the background wait while one is waiting. Work that isn't for the page about to be shown leaves the GPU to the
 * reader while it scrolls (a short pause between bands).
 */
object GarasuPageUpscaler {

    enum class Priority { Reader, Download, Background }

    enum class Result {
        /** The JPEG was written. */
        Upscaled,

        /** The page stays as it is (animated, too small or too big, out of memory, couldn't be read). */
        Kept,

        /** Upscaling doesn't work on this device (it drew a page wrong); it's turned off. */
        Broken,
    }

    private const val QUALITY = 92

    /** No image file can be wider or taller than this (JPEG's limit). */
    private const val MAX_SIDE = 65_535

    /** Results checked against their page this run of the app (a broken GPU shows on the first one). */
    private const val CHECKS = 3

    private const val PREFS = "garasu_page_upscaler"
    private const val PREF_BROKEN = "broken"

    private val readerPreferences: ReaderPreferences by lazy { Injekt.get<ReaderPreferences>() }
    private val gate = Mutex()
    private val readerWaiting = MutableStateFlow(0)

    @Volatile
    private var checked = 0

    /** Downloaded files that were upscaled, by chapter id, until the chapter is archived. */
    private val downloaded = ConcurrentHashMap<Long, MutableSet<String>>()

    fun isEnabled(): Boolean = readerPreferences.garasuUpscaleDownloads.get()

    fun variant(): GarasuAnime4K.Variant = if (readerPreferences.garasuUpscaleDenoise.get()) {
        GarasuAnime4K.Variant.Denoise
    } else {
        GarasuAnime4K.Variant.Upscale
    }

    fun isBroken(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_BROKEN, false)

    /** Turned on again: tries this device again. */
    fun clearBroken(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREF_BROKEN, false).apply()
        checked = 0
    }

    /** Whether pages can be upscaled now (switched on, and it works on this device). */
    fun canUpscale(context: Context): Boolean =
        isEnabled() && !isBroken(context) && GarasuAnime4K.isAvailable(context)

    /** Runs [block] with the GPU to itself (between pages being upscaled for the reader or downloads). */
    suspend fun <T> exclusive(block: suspend () -> T): T = gate.withLock { block() }

    /**
     * Writes the upscaled JPEG of the image in [bytes] to [open]'s stream. [yieldToReader] says whether to pause
     * between bands while the reader scrolls (work nobody is waiting for).
     */
    suspend fun upscaleToJpeg(
        context: Context,
        bytes: ByteArray,
        priority: Priority,
        yieldToReader: () -> Boolean = { priority != Priority.Reader },
        beforeBand: suspend () -> Unit = {},
        open: () -> OutputStream,
    ): Result {
        if (!canUpscale(context)) return Result.Kept
        if (ImageUtil.isAnimatedAndSupported(Buffer().write(bytes))) return Result.Kept
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 16 || bounds.outHeight < 16) return Result.Kept
        if (bounds.outWidth * 2L > MAX_SIDE || bounds.outHeight * 2L > MAX_SIDE) return Result.Kept

        // The reader's pages are counted while they wait, and downloads and the background let them go first
        var waiting = priority == Priority.Reader
        if (waiting) readerWaiting.update { it + 1 }
        try {
            if (priority != Priority.Reader) readerWaiting.first { it == 0 }
            return gate.withLock {
                if (waiting) {
                    readerWaiting.update { it - 1 }
                    waiting = false
                }
                try {
                    upscaleLocked(context, bytes, yieldToReader, beforeBand, open)
                } catch (e: OutOfMemoryError) {
                    logcat(LogPriority.WARN) { "Garasu: not enough memory to upscale a page" }
                    Result.Kept
                }
            }
        } finally {
            // Cancelled before its turn
            if (waiting) readerWaiting.update { it - 1 }
        }
    }

    private suspend fun upscaleLocked(
        context: Context,
        bytes: ByteArray,
        yieldToReader: () -> Boolean,
        beforeBand: suspend () -> Unit,
        open: () -> OutputStream,
    ): Result {
        if (!GarasuAnime4K.prepare(context, variant())) return Result.Kept
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val page = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return Result.Kept
        try {
            val upscaled = GarasuAnime4K.upscale2x(page) {
                beforeBand()
                // Leave the GPU to the reader for a moment while it scrolls
                if (yieldToReader() && GarasuChapterUpscaler.isScrolling()) delay(12)
            } ?: return Result.Kept
            try {
                if (checked < CHECKS) {
                    checked++
                    if (GarasuUpscaler.looksBroken(page, upscaled)) {
                        logcat(LogPriority.ERROR) { "Garasu: Anime4K drew a page wrong; upscaling is off" }
                        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putBoolean(PREF_BROKEN, true).apply()
                        return Result.Broken
                    }
                }
                val written = open().buffered().use { upscaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                return if (written) Result.Upscaled else Result.Kept
            } finally {
                upscaled.recycle()
            }
        } finally {
            page.recycle()
        }
    }

    /**
     * Downloader: upscales the page saved as "[name].*" in [dir] (and its parts, if a tall page was split) into
     * "[name].jpg", replacing it. The original is set aside until the new file has its name.
     */
    suspend fun upscaleDownloadedPage(context: Context, chapterId: Long, dir: UniFile, name: String) {
        if (!canUpscale(context)) return
        val files = dir.listFiles().orEmpty().filter { file ->
            val fileName = file.name ?: return@filter false
            file.isFile && !fileName.endsWith(".tmp") &&
                (fileName.startsWith("$name.") || fileName.startsWith("${name}__")) &&
                ImageUtil.isImage(fileName)
        }
        for (file in files) {
            val fileName = file.name ?: continue
            val base = fileName.substringBeforeLast('.')
            val finalName = "$base.jpg"
            val tempName = "$base.garasu.tmp"
            val asideName = "$base.original.tmp"
            dir.findFile(tempName)?.delete()
            val temp = dir.createFile(tempName) ?: continue
            val bytes = file.openInputStream().use { it.readBytes() }
            val result = upscaleToJpeg(context, bytes, Priority.Download) { temp.openOutputStream() }
            if (result != Result.Upscaled) {
                temp.delete()
                if (result == Result.Broken) return
                continue
            }
            dir.findFile(asideName)?.delete()
            if (!file.renameTo(asideName)) {
                temp.delete()
                continue
            }
            if (!temp.renameTo(finalName)) {
                dir.findFile(asideName)?.renameTo(fileName)
                temp.delete()
                continue
            }
            dir.findFile(asideName)?.delete()
            downloaded.getOrPut(chapterId) { ConcurrentHashMap.newKeySet() }.add(finalName)
        }
    }

    /**
     * Downloader, once every page is in [dir]: writes [GarasuChapterUpscaler.MARKER] listing the pages that were
     * upscaled (by their place in the chapter), so the reader and the background upscaler know. False if none were.
     */
    fun finishDownload(chapterId: Long, dir: UniFile): Boolean {
        val names = downloaded.remove(chapterId) ?: return false
        if (names.isEmpty()) return false
        val images = dir.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) }
            .mapNotNull { it.name }
            .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
        val upscaled = images.withIndex().filter { it.value in names }.map { it.index }
        val marker = GarasuChapterUpscaler.markerText(upscaled)
        dir.findFile(GarasuChapterUpscaler.MARKER)?.delete()
        val file = dir.createFile(GarasuChapterUpscaler.MARKER) ?: return false
        file.openOutputStream().use { it.write(marker.toByteArray()) }
        return true
    }
}
// KMK <--
