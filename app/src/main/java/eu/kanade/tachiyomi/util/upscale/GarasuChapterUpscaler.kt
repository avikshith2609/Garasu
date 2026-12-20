package eu.kanade.tachiyomi.util.upscale

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.Downloader
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.archive.ZipWriter
import mihon.core.archive.archiveReader
import okio.Buffer
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

// KMK -->
/**
 * Garasu: upscales every downloaded chapter ahead of reading, so the reader never upscales while it scrolls.
 *
 * - [GarasuUpscaleJob] runs [run]: the chapter open in the reader first (from the page being read, then the next
 *   chapter), then chapters that just downloaded, then every other downloaded chapter (unread ones first).
 * - Each page is upscaled a tile at a time, pausing while the reader scrolls, when the battery is low or saver is
 *   on (unless charging), and when the device runs hot. Every result is checked against the page; if the fast GPU
 *   set-up draws it wrong it moves to the full-precision one, and if that does too it stops for good on this device.
 * - Pages are kept in the app's own files until the whole chapter is done; the reader shows them in place of the
 *   originals meanwhile ([readyPage]). Then the chapter's CBZ is rewritten with them, replacing the originals (a
 *   folder chapter becomes a CBZ), and marked with [MARKER]. That waits while the reader has the series open.
 */
object GarasuChapterUpscaler {

    enum class Pause { Scrolling, Battery, Heat }

    /** What the settings show. */
    data class Status(
        val running: Boolean = false,
        val chapterId: Long? = null,
        val manga: String? = null,
        val chapter: String? = null,
        val page: Int = 0,
        val pages: Int = 0,
        val paused: Pause? = null,
        val chaptersDone: Int = 0,
        val unsupported: Boolean = false,
        /** Done chapters wait for the reader to leave their series before their pages are replaced. */
        val waitingForReader: Boolean = false,
    )

    private data class Item(val manga: Manga, val chapter: Chapter)

    /** Thrown from inside the work when the switch is turned off. */
    private class TurnedOff : CancellationException("Upscaling was turned off")

    private data class Reading(val manga: Manga, val chapter: Chapter, val page: Int, val next: Chapter?)

    /** A chapter's pages in reading order, as the reader numbers them. */
    private class ChapterPages(val names: List<String>, val open: (String) -> InputStream, val close: () -> Unit)

    /** Entry written into every upscaled CBZ; it lists the pages that were upscaled ([upscaledPages]). */
    const val MARKER = "garasu-upscaled.txt"

    private const val UPSCALED_PAGES = "Upscaled pages: "

    /** The pages (indices) an upscaled CBZ's [MARKER] says were upscaled; every page if it doesn't say. */
    fun upscaledPages(marker: String, pageCount: Int): Set<Int> {
        val line = marker.lineSequence().firstOrNull { it.startsWith(UPSCALED_PAGES) }
            ?: return (0 until pageCount).toSet()
        return line.removePrefix(UPSCALED_PAGES).split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
    }

    private const val WORK_DIR = "garasu_upscale"
    private const val TOTAL_FILE = "pages"
    private const val PREFS = "garasu_chapter_upscaler"
    private const val PREF_DONE = "done"
    private const val PREF_UNSUPPORTED = "unsupported"
    private const val PREF_LARGE_PAGES = "large_pages"
    private const val BACKUP_SUFFIX = ".garasu" + Downloader.TMP_DIR_SUFFIX

    /** No image file can be taller or wider than this (JPEG's limit), so a page twice as big is left as it is. */
    private const val MAX_SIDE = 65_535

    /** WebP can't be taller or wider than this; larger results are saved as JPEG. */
    private const val WEBP_MAX_SIDE = 16383

    private const val QUALITY = 90

    private val context: Application by lazy { Injekt.get<Application>() }
    private val readerPreferences: ReaderPreferences by lazy { Injekt.get<ReaderPreferences>() }

    private val scrolling = MutableStateFlow(false)
    private val reading = MutableStateFlow<Reading?>(null)

    /** Bumped whenever there's something new to look at (a download, the reader moving, the switch). */
    private val changes = MutableStateFlow(0L)

    /** Chapters that just downloaded, in order. */
    private val justDownloaded = ConcurrentLinkedDeque<Item>()

    /** Every downloaded chapter, found once per run of the app. */
    private var scanned: ArrayDeque<Item>? = null

    /** Chapters that can't be done in this run of the app (not downloaded, encrypted, unreadable). */
    private val skipped: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Chapters whose pages are all done, waiting to replace their originals. */
    private val toFinish = linkedMapOf<Long, Item>()

    private val mutableStatus = MutableStateFlow(Status())
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    @Volatile
    private var isRunning = false

    private var mode = GarasuUpscaler.MODE_GPU

    private var checkedAt = 0L
    private var lastPause: Pause? = null

    fun isEnabled(): Boolean = readerPreferences.garasuUpscaleDownloads.get()

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isUnsupported(): Boolean = prefs().getBoolean(PREF_UNSUPPORTED, false)

    /** Turned on (again): tries this device again and starts. */
    fun onEnabled() {
        prefs().edit().putBoolean(PREF_UNSUPPORTED, false).apply()
        mutableStatus.update { it.copy(unsupported = false) }
        skipped.clear()
        bump()
        requestStart(force = true)
    }

    private fun bump() = changes.update { it + 1 }

    private fun isFinished(chapterId: Long): Boolean =
        prefs().getStringSet(PREF_DONE, emptySet())!!.contains(chapterId.toString())

    private fun markFinished(chapterId: Long, finished: Boolean) {
        val done = prefs().getStringSet(PREF_DONE, emptySet())!!.toMutableSet()
        if (finished) done.add(chapterId.toString()) else done.remove(chapterId.toString())
        prefs().edit().putStringSet(PREF_DONE, done).apply()
    }

    private fun workDir(chapterId: Long) = File(File(context.filesDir, WORK_DIR), chapterId.toString())

    /** The upscaled page the reader can show in place of [index] of [chapterId], while its chapter isn't done. */
    fun readyPage(chapterId: Long, index: Int): File? {
        if (!isEnabled()) return null
        return upscaledFile(workDir(chapterId), index)
    }

    /** The reader's scrolling: work waits while it's true. */
    fun setScrolling(busy: Boolean) {
        scrolling.value = busy
    }

    /** The reader shows [page] of a downloaded [chapter]; [next] is the chapter after it. */
    fun reading(manga: Manga, chapter: Chapter, page: Int, next: Chapter?) {
        val previous = reading.value
        reading.value = Reading(manga, chapter, page, next)
        if (previous?.chapter?.id != chapter.id || previous.page != page) bump()
        if (!isFinished(chapter.id)) requestStart(force = false)
    }

    /** The reader closed. */
    fun stopReading() {
        reading.value = null
        scrolling.value = false
        bump()
    }

    /** A chapter finished downloading (again): it's upscaled after the one being read. */
    fun enqueueDownloaded(manga: Manga, chapter: Chapter) {
        markFinished(chapter.id, false)
        skipped.remove(chapter.id)
        workDir(chapter.id).deleteRecursively()
        justDownloaded.addLast(Item(manga, chapter))
        bump()
        requestStart(force = true)
    }

    private var lastStart = 0L

    /** Starts the job unless it's running (or, unless [force], was started in the last 10 seconds). */
    fun requestStart(force: Boolean) {
        if (!isEnabled() || isUnsupported() || isRunning) return
        val now = System.currentTimeMillis()
        if (!force && now - lastStart < 10_000) return
        lastStart = now
        GarasuUpscaleJob.start(context)
    }

    /** How many chapters have been upscaled on this device. */
    fun finishedCount(): Int = prefs().getStringSet(PREF_DONE, emptySet())!!.size

    /** Works until there's nothing left (or it's turned off, or stopped); [status] follows the progress. */
    suspend fun run() {
        if (!isEnabled() || isUnsupported() || !GarasuUpscaler.isAvailable(context)) return
        isRunning = true
        mutableStatus.update { Status(running = true, chaptersDone = it.chaptersDone) }
        try {
            mode = GarasuUpscaler.savedMode(context).coerceAtMost(GarasuUpscaler.MODE_GPU_FULL)
            if (!GarasuUpscaler.prepare(context, mode)) return
            mode = GarasuUpscaler.mode() ?: return
            if (!prefs().getBoolean(PREF_LARGE_PAGES, false)) {
                // Large pages used to be left as they were: chapters in progress try them again
                File(context.filesDir, WORK_DIR).listFiles()?.forEach { chapter ->
                    chapter.listFiles { file -> file.extension == "orig" }?.forEach { it.delete() }
                }
                prefs().edit().putBoolean(PREF_LARGE_PAGES, true).apply()
            }
            if (scanned == null) scanned = ArrayDeque(scanDownloaded())

            while (currentCoroutineContext().isActive && isEnabled() && !isUnsupported()) {
                finishWaiting()
                val item = next()
                if (item == null) {
                    // Done ones wait for the reader to leave their series; anything new wakes this up
                    if (toFinish.isEmpty() || reading.value == null) break
                    mutableStatus.update {
                        it.copy(
                            chapterId = null,
                            manga = null,
                            chapter = null,
                            page = 0,
                            pages = 0,
                            waitingForReader = true,
                        )
                    }
                    val seen = changes.value
                    withTimeoutOrNull(60_000) { changes.first { it != seen } }
                    continue
                }
                try {
                    upscaleChapter(item)
                } catch (e: TurnedOff) {
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.WARN, e) { "Garasu upscaler: chapter ${item.chapter.id} stopped" }
                    skipped.add(item.chapter.id)
                }
            }
            finishWaiting()
        } finally {
            isRunning = false
            mutableStatus.update { Status(chaptersDone = it.chaptersDone, unsupported = isUnsupported()) }
            // A download that finished as this run ended gets a run of its own
            if (justDownloaded.isNotEmpty()) requestStart(force = true)
        }
    }

    private fun available(chapter: Chapter) = !isFinished(chapter.id) && chapter.id !in skipped

    private fun next(): Item? {
        reading.value?.let { r ->
            if (available(r.chapter) && r.chapter.id !in toFinish) return Item(r.manga, r.chapter)
            r.next?.let { next ->
                if (next.mangaId == r.manga.id && available(next) && next.id !in toFinish) return Item(r.manga, next)
            }
        }
        while (true) {
            val item = justDownloaded.pollFirst() ?: break
            if (available(item.chapter) && item.chapter.id !in toFinish) return item
        }
        val queue = scanned ?: return null
        while (queue.isNotEmpty()) {
            val item = queue.removeFirst()
            if (available(item.chapter) && item.chapter.id !in toFinish) return item
        }
        return null
    }

    /** Every downloaded chapter of the library that isn't done: unread ones first, in reading order. */
    private suspend fun scanDownloaded(): List<Item> {
        val downloadManager = Injekt.get<DownloadManager>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val unread = mutableListOf<Item>()
        val read = mutableListOf<Item>()
        for (manga in Injekt.get<GetFavorites>().await()) {
            if (downloadManager.getDownloadCount(manga) == 0) continue
            for (chapter in getChapters.await(manga.id).sortedBy { it.chapterNumber }) {
                if (isFinished(chapter.id)) continue
                val downloaded = downloadManager.isChapterDownloaded(
                    chapter.name,
                    chapter.scanlator,
                    chapter.url,
                    manga.ogTitle,
                    manga.source,
                )
                if (!downloaded) continue
                if (chapter.read) read.add(Item(manga, chapter)) else unread.add(Item(manga, chapter))
            }
        }
        return unread + read
    }

    private fun findChapterFile(item: Item): UniFile? {
        val source = Injekt.get<SourceManager>().getOrStub(item.manga.source)
        return Injekt.get<DownloadProvider>().findChapterDir(
            item.chapter.name,
            item.chapter.scanlator,
            item.chapter.url,
            item.manga.ogTitle,
            source,
        )
    }

    /** The chapter's pages, numbered as the reader numbers them (DownloadPageLoader); null if it can't be read. */
    private fun openPages(file: UniFile): ChapterPages? {
        if (file.isFile) {
            val reader = file.archiveReader(context)
            if (reader.encrypted) {
                reader.close()
                return null
            }
            val names = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toList() }
            if (MARKER in names) {
                reader.close()
                return ChapterPages(emptyList(), { error("done") }, {})
            }
            val images = names
                .filter { name -> ImageUtil.isImage(name) { reader.getInputStream(name)!! } }
                .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
            return ChapterPages(images, { reader.getInputStream(it)!! }, { reader.close() })
        }
        val files = file.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) { it.openInputStream() } }
            .sortedBy { it.name }
        val byName = files.associateBy { it.name.orEmpty() }
        return ChapterPages(files.map { it.name.orEmpty() }, { byName.getValue(it).openInputStream() }, {})
    }

    private fun isPageDone(dir: File, index: Int) =
        File(dir, "$index.webp").exists() || File(dir, "$index.jpg").exists() || File(dir, "$index.orig").exists()

    private suspend fun upscaleChapter(item: Item) {
        val file = findChapterFile(item)
        if (file == null) {
            workDir(item.chapter.id).deleteRecursively()
            skipped.add(item.chapter.id)
            return
        }
        val pages = openPages(file)
        if (pages == null) {
            skipped.add(item.chapter.id)
            return
        }
        try {
            if (pages.names.isEmpty()) {
                // Already upscaled (the CBZ has the marker)
                markFinished(item.chapter.id, true)
                workDir(item.chapter.id).deleteRecursively()
                return
            }
            val total = pages.names.size
            val dir = workDir(item.chapter.id)
            dir.mkdirs()
            val totalFile = File(dir, TOTAL_FILE)
            if (totalFile.readTextOrNull()?.toIntOrNull() != total) {
                // New, or the chapter changed since: start over
                dir.listFiles()?.forEach { it.delete() }
                totalFile.writeText(total.toString())
            }

            while (true) {
                val r = reading.value
                // The reader moved to another chapter that still needs doing: that one goes first
                if (r != null && r.chapter.id != item.chapter.id && available(r.chapter) &&
                    r.chapter.id !in toFinish
                ) {
                    justDownloaded.addFirst(item)
                    return
                }
                // A little past the page being read: the reader has already loaded the next page or two
                val from = if (r?.chapter?.id == item.chapter.id) (r.page + 2).coerceIn(0, total - 1) else 0
                val index = (from until total).firstOrNull { !isPageDone(dir, it) }
                    ?: (0 until from).firstOrNull { !isPageDone(dir, it) }
                    ?: break
                val doneCount = (0 until total).count { isPageDone(dir, it) }
                mutableStatus.update {
                    it.copy(
                        running = true,
                        waitingForReader = false,
                        chapterId = item.chapter.id,
                        manga = item.manga.title,
                        chapter = item.chapter.name,
                        page = doneCount,
                        pages = total,
                    )
                }
                if (!upscalePage(pages, index, dir)) return
            }
        } finally {
            pages.close()
        }
        toFinish[item.chapter.id] = item
    }

    /** Upscales page [index] into [dir]; false if this device draws pages wrong (everything stops). */
    private suspend fun upscalePage(pages: ChapterPages, index: Int, dir: File): Boolean {
        waitUntilAllowed()
        val bytes = pages.open(pages.names[index]).use { it.readBytes() }
        val keep = File(dir, "$index.orig")

        if (ImageUtil.isAnimatedAndSupported(Buffer().write(bytes))) {
            keep.createNewFile()
            return true
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val tooSmall = bounds.outWidth < 16 || bounds.outHeight < 16
        val tooBig = bounds.outWidth * 2L > MAX_SIDE || bounds.outHeight * 2L > MAX_SIDE
        if (tooSmall || tooBig) {
            keep.createNewFile()
            return true
        }
        // Large pages are upscaled too; only if there isn't the memory for one does it keep its original
        return try {
            upscaleDecoded(bytes, index, dir, keep)
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.WARN) {
                "Garasu upscaler: not enough memory for page $index (${bounds.outWidth}×${bounds.outHeight})"
            }
            keep.createNewFile()
            true
        }
    }

    private suspend fun upscaleDecoded(bytes: ByteArray, index: Int, dir: File, keep: File): Boolean {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val page = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (page == null) {
            keep.createNewFile()
            return true
        }
        try {
            while (true) {
                // The Upscale test may have loaded another set-up meanwhile
                if (GarasuUpscaler.mode() != mode && !GarasuUpscaler.prepare(context, mode)) return false
                val upscaled = GarasuUpscaler.upscale2xInSteps(page) { waitUntilAllowed() }
                if (upscaled == null) {
                    keep.createNewFile()
                    return true
                }
                try {
                    if (GarasuUpscaler.looksBroken(page, upscaled)) {
                        logcat(LogPriority.WARN) { "Garasu upscaler: set-up $mode drew a page wrong" }
                        val safer = GarasuUpscaler.MODE_GPU_FULL
                        if (mode == GarasuUpscaler.MODE_GPU && GarasuUpscaler.prepare(context, safer)) {
                            mode = GarasuUpscaler.mode() ?: return false
                            GarasuUpscaler.saveMode(context, mode)
                            continue
                        }
                        prefs().edit().putBoolean(PREF_UNSUPPORTED, true).apply()
                        mutableStatus.update { it.copy(unsupported = true) }
                        return false
                    }
                    if (!save(upscaled, dir, index)) keep.createNewFile()
                    return true
                } finally {
                    upscaled.recycle()
                }
            }
        } finally {
            page.recycle()
        }
    }

    /** Writes the page next to its final name first, so the reader never reads half of one; false if it can't. */
    private fun save(bitmap: Bitmap, dir: File, index: Int): Boolean {
        val webp = bitmap.width <= WEBP_MAX_SIDE && bitmap.height <= WEBP_MAX_SIDE
        val format = when {
            !webp -> Bitmap.CompressFormat.JPEG
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Bitmap.CompressFormat.WEBP_LOSSY
            else -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        }
        val name = if (webp) "$index.webp" else "$index.jpg"
        val temp = File(dir, "$name.tmp")
        val written = temp.outputStream().buffered().use { bitmap.compress(format, QUALITY, it) }
        if (!written || temp.length() == 0L || !temp.renameTo(File(dir, name))) {
            logcat(LogPriority.WARN) {
                "Garasu upscaler: couldn't save page $index (${bitmap.width}×${bitmap.height})"
            }
            temp.delete()
            return false
        }
        return true
    }

    /** Waits while the reader scrolls, the battery is low (or saver is on) without a charger, or it's hot. */
    private suspend fun waitUntilAllowed() {
        while (true) {
            if (!isEnabled()) throw TurnedOff()
            val pause = when {
                scrolling.value -> Pause.Scrolling
                else -> devicePause()
            }
            if (mutableStatus.value.paused != pause) mutableStatus.update { it.copy(paused = pause) }
            when (pause) {
                null -> return
                Pause.Scrolling -> {
                    scrolling.first { !it }
                    // Not between two flicks
                    delay(400)
                }
                else -> delay(30_000)
            }
        }
    }

    /** Battery and heat, checked at most every 30 seconds. */
    private fun devicePause(): Pause? {
        val now = System.currentTimeMillis()
        if (now - checkedAt < 30_000) return lastPause
        checkedAt = now
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val hot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        lastPause = when {
            hot -> Pause.Heat
            !charging && (percent < 20 || power.isPowerSaveMode) -> Pause.Battery
            else -> null
        }
        return lastPause
    }

    /** Replaces the originals of the done chapters whose series isn't open in the reader. */
    private fun finishWaiting() {
        val open = reading.value?.manga?.id
        val ready = toFinish.values.filter { it.manga.id != open }
        for (item in ready) {
            toFinish.remove(item.chapter.id)
            try {
                if (replaceOriginals(item)) {
                    markFinished(item.chapter.id, true)
                    workDir(item.chapter.id).deleteRecursively()
                    mutableStatus.update { it.copy(chaptersDone = it.chaptersDone + 1) }
                } else {
                    skipped.add(item.chapter.id)
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Garasu upscaler: couldn't replace chapter ${item.chapter.id}" }
                skipped.add(item.chapter.id)
            }
        }
    }

    /**
     * Writes the chapter again as a CBZ with the upscaled pages in place of the originals (and [MARKER]), checks it,
     * then swaps it in: the old CBZ is renamed aside first and only deleted once the new one has its name. A folder
     * chapter becomes a CBZ of the same name (the download cache and the reader find either).
     */
    private fun replaceOriginals(item: Item): Boolean {
        val file = findChapterFile(item) ?: return false
        val parent = file.parentFile ?: return false
        val fileName = file.name ?: return false
        val dir = workDir(item.chapter.id)
        val total = File(dir, TOTAL_FILE).readTextOrNull()?.toIntOrNull() ?: return false
        val archiveName = if (file.isFile) fileName else "$fileName.cbz"

        val pages = openPages(file) ?: return false
        val temp = try {
            if (pages.names.size != total) return false
            writeUpscaledArchive(file, pages, dir, parent, archiveName + Downloader.TMP_DIR_SUFFIX) ?: return false
        } finally {
            pages.close()
        }

        // The new CBZ must open, and have the marker and every page
        val pagesInNew = temp.archiveReader(context).use { reader ->
            val names = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toList() }
            if (MARKER !in names) return@use -1
            names.count { name -> name != MARKER && ImageUtil.isImage(name) { reader.getInputStream(name)!! } }
        }
        if (pagesInNew != total) {
            temp.delete()
            return false
        }

        if (file.isFile) {
            val backupName = archiveName + BACKUP_SUFFIX
            parent.findFile(backupName)?.delete()
            if (!file.renameTo(backupName)) {
                temp.delete()
                return false
            }
            if (!temp.renameTo(archiveName)) {
                parent.findFile(backupName)?.renameTo(archiveName)
                temp.delete()
                return false
            }
            parent.findFile(backupName)?.delete()
        } else {
            if (!temp.renameTo(archiveName)) {
                temp.delete()
                return false
            }
            file.listFiles()?.forEach { it.delete() }
            file.delete()
        }
        return true
    }

    /** The new CBZ, named [tempName] next to the chapter; null (and nothing left behind) if it couldn't be made. */
    private fun writeUpscaledArchive(
        file: UniFile,
        pages: ChapterPages,
        dir: File,
        parent: UniFile,
        tempName: String,
    ): UniFile? {
        val reader = if (file.isFile) file.archiveReader(context) else null
        try {
            // Every file of the chapter, in its order (the CBZ's own order, or by name in a folder)
            val everything: List<String>
            val open: (String) -> InputStream
            if (reader != null) {
                everything = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toList() }
                open = { reader.getInputStream(it)!! }
            } else {
                val files = file.listFiles().orEmpty().filter { it.isFile && it.name != null }.sortedBy { it.name }
                val byName = files.associateBy { it.name!! }
                everything = files.map { it.name!! }
                open = { byName.getValue(it).openInputStream() }
            }

            parent.findFile(tempName)?.delete()
            val temp = parent.createFile(tempName) ?: return null
            var complete = false
            try {
                val upscaledPages = mutableListOf<Int>()
                ZipWriter(context, temp).use { zip ->
                    for (name in everything) {
                        val index = pages.names.indexOf(name)
                        val upscaled = if (index >= 0) upscaledFile(dir, index) else null
                        if (index >= 0 && upscaled == null && !File(dir, "$index.orig").exists()) return null
                        if (upscaled != null) {
                            upscaledPages += index
                            val newName = name.substringBeforeLast('.') + "." + upscaled.extension
                            val unique = newName == name || newName !in everything
                            zip.write(upscaled.readBytes(), if (unique) newName else name)
                        } else {
                            zip.write(open(name).use { it.readBytes() }, name)
                        }
                    }
                    val marker = "Upscaled 2x by Garasu (Real-ESRGAN animevideov3)\n" +
                        UPSCALED_PAGES + upscaledPages.sorted().joinToString(",") + "\n"
                    zip.write(marker.toByteArray(), MARKER)
                }
                complete = true
                return temp
            } finally {
                if (!complete) temp.delete()
            }
        } finally {
            reader?.close()
        }
    }

    private fun upscaledFile(dir: File, index: Int): File? =
        File(dir, "$index.webp").takeIf { it.isFile } ?: File(dir, "$index.jpg").takeIf { it.isFile }

    private fun File.readTextOrNull(): String? = try {
        if (isFile) readText().trim() else null
    } catch (e: Exception) {
        null
    }
}
// KMK <--
