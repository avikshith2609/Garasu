package eu.kanade.tachiyomi.util.upscale

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.Downloader
import eu.kanade.tachiyomi.source.online.HttpSource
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
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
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

    /**
     * A chapter's pages in reading order, as the reader numbers them, and [done]: those its marker already accounts
     * for (left as they are when the chapter is written again).
     */
    private class ChapterPages(
        val names: List<String>,
        val open: (String) -> InputStream,
        val close: () -> Unit,
        val done: Map<Int, Done> = emptyMap(),
    )

    /** How a page is accounted for already: upscaled (where and with how many bits, if known), or kept for good. */
    private data class Done(
        val upscaled: Boolean,
        val on: GarasuNpu.Accelerator? = null,
        val bits: Int? = null,
        val kept: String? = null,
        /** Not in the marker: it's already as wide as the upscaled pages (so the marker is written again). */
        val inferred: Boolean = false,
    )

    /** Entry written into every upscaled CBZ; it lists the pages that were upscaled ([upscaledPages]). */
    const val MARKER = "garasu-upscaled.txt"

    private const val UPSCALED_PAGES = "Upscaled pages: "

    /** A [MARKER] line listing the pages kept for good, and why: "Kept pages: 3:animated,9:size". */
    private const val KEPT_PAGES = "Kept pages: "

    /** A [MARKER] line listing the pages upscaled on an accelerator: "Upscaled on the npu: 0,1,2". */
    private fun onLine(accelerator: GarasuNpu.Accelerator) = "Upscaled on the ${accelerator.tag}: "

    /** A [MARKER] line listing the pages upscaled with [bits] bits: "Upscaled in 16 bits: 0,1,2". */
    private fun bitsLine(bits: Int) = "Upscaled in $bits bits: "

    /**
     * What [MARKER] says: the pages (by their place in the chapter) that were upscaled, where each was ([on]: the NPU
     * or the GPU) and with how many bits ([bits]), for the reader's badge (pages it doesn't know aren't listed there).
     */
    fun markerText(
        upscaledPages: List<Int>,
        on: Map<Int, GarasuNpu.Accelerator> = emptyMap(),
        bits: Map<Int, Int> = emptyMap(),
        kept: Map<Int, String> = emptyMap(),
    ): String = buildString {
        append("Upscaled 2x by Garasu\n")
        append(UPSCALED_PAGES).append(upscaledPages.sorted().joinToString(",")).append("\n")
        GarasuNpu.Accelerator.entries.forEach { accelerator ->
            val pages = on.filterValues { it == accelerator }.keys.sorted()
            if (pages.isNotEmpty()) append(onLine(accelerator)).append(pages.joinToString(",")).append("\n")
        }
        bits.values.toSortedSet().forEach { value ->
            val pages = bits.filterValues { it == value }.keys.sorted()
            append(bitsLine(value)).append(pages.joinToString(",")).append("\n")
        }
        if (kept.isNotEmpty()) {
            append(KEPT_PAGES).append(kept.toSortedMap().entries.joinToString(",") { "${it.key}:${it.value}" })
            append("\n")
        }
    }

    /** The pages an upscaled chapter's [MARKER] says were kept for good, and why ([GarasuPageUpscaler.Kept] tags). */
    fun keptPages(marker: String): Map<Int, String> {
        val line = marker.lineSequence().firstOrNull { it.startsWith(KEPT_PAGES) } ?: return emptyMap()
        return line.removePrefix(KEPT_PAGES).split(',').mapNotNull { entry ->
            val index = entry.substringBefore(':').trim().toIntOrNull() ?: return@mapNotNull null
            index to entry.substringAfter(':', "").trim()
        }.toMap()
    }

    /** With how many bits an upscaled chapter's [MARKER] says each page was upscaled (if it says). */
    fun upscaledBits(marker: String): Map<Int, Int> = buildMap {
        marker.lineSequence().forEach { line ->
            if (!line.startsWith("Upscaled in ") || " bits: " !in line) return@forEach
            val value = line.removePrefix("Upscaled in ").substringBefore(" bits: ").toIntOrNull() ?: return@forEach
            line.substringAfter(" bits: ").split(',').mapNotNull { it.trim().toIntOrNull() }.forEach { put(it, value) }
        }
    }

    /** Where an upscaled chapter's [MARKER] says each page was upscaled (pages it doesn't say aren't there). */
    fun upscaledOn(marker: String): Map<Int, GarasuNpu.Accelerator> = buildMap {
        GarasuNpu.Accelerator.entries.forEach { accelerator ->
            val line = marker.lineSequence().firstOrNull { it.startsWith(onLine(accelerator)) } ?: return@forEach
            line.removePrefix(onLine(accelerator)).split(',').mapNotNull { it.trim().toIntOrNull() }
                .forEach { put(it, accelerator) }
        }
    }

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

    /** Downloaded chapters an older version upscaled (Anime4K, or before pages said where they were upscaled). */
    private const val PREF_OLDER = "older"
    private const val PREF_UNSUPPORTED = "unsupported"
    private const val PREF_LARGE_PAGES = "large_pages"

    /**
     * Downloaded chapters a download left part-way upscaled (a page failed, or the download stopped and went on):
     * they're finished without waiting for a charger, as only a few pages are left.
     */
    private const val PREF_SOON = "soon"

    /** The downloaded chapters upscaled part-way before [PREF_SOON] were looked for. */
    private const val PREF_SOON_FOUND = "soon_found"
    private const val BACKUP_SUFFIX = ".garasu" + Downloader.TMP_DIR_SUFFIX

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

    /** Whether a run is going (a second job that starts meanwhile leaves it the work). */
    val isBusy: Boolean get() = isRunning


    private var checkedAt = 0L
    private var lastPause: Pause? = null

    fun isEnabled(): Boolean = readerPreferences.garasuUpscaleDownloads.get()

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isUnsupported(): Boolean = prefs().getBoolean(PREF_UNSUPPORTED, false)

    /** Turned on (again): tries this device again and starts. */
    fun onEnabled() {
        prefs().edit().putBoolean(PREF_UNSUPPORTED, false).apply()
        GarasuPageUpscaler.clearBroken(context)
        mutableStatus.update { it.copy(unsupported = false) }
        skipped.clear()
        bump()
        requestStart(force = true)
    }

    private fun bump() = changes.update { it + 1 }

    private fun isFinished(chapterId: Long): Boolean =
        prefs().getStringSet(PREF_DONE, emptySet())!!.contains(chapterId.toString())

    private fun finishedIds(): Set<Long> =
        prefs().getStringSet(PREF_DONE, emptySet())!!.mapNotNullTo(HashSet()) { it.toLongOrNull() }

    private val mutableUpscaledChapters by lazy { MutableStateFlow(finishedIds()) }

    /**
     * The chapters whose pages are upscaled (as they downloaded, or in the background), for the "Upscaled" badges.
     * It can hold chapters deleted since: check that a chapter is downloaded too.
     */
    val upscaledChapters: StateFlow<Set<Long>> get() = mutableUpscaledChapters

    private val mutableOlderUpscales by lazy {
        MutableStateFlow<Set<Long>>(
            prefs().getStringSet(PREF_OLDER, emptySet())!!.mapNotNullTo(HashSet()) { it.toLongOrNull() },
        )
    }

    /**
     * Downloaded chapters an older version upscaled: their markers don't say where pages were upscaled (Anime4K's
     * time, or Real-ESRGAN's before r101). Their originals are gone, so redoing them means downloading them again
     * ([redownloadOlder]). Worked out once a run of the app, when the background job starts.
     */
    val olderUpscales: StateFlow<Set<Long>> get() = mutableOlderUpscales

    @Synchronized
    private fun setOlder(ids: Set<Long>) {
        prefs().edit().putStringSet(PREF_OLDER, ids.mapTo(HashSet()) { it.toString() }).apply()
        mutableOlderUpscales.value = ids
    }

    private fun removeOlder(chapterId: Long) {
        if (chapterId in mutableOlderUpscales.value) setOlder(mutableOlderUpscales.value - chapterId)
    }

    /** Whether [marker] is an older version's: no line saying where pages were upscaled, and pages upscaled. */
    private fun isOlderMarker(marker: String): Boolean {
        if (marker.lineSequence().any { line -> GarasuNpu.Accelerator.entries.any { line.startsWith(onLine(it)) } }) {
            return false
        }
        val pages = marker.lineSequence().firstOrNull { it.startsWith(UPSCALED_PAGES) } ?: return true
        return pages.removePrefix(UPSCALED_PAGES).isNotBlank()
    }

    private fun readMarker(file: UniFile): String? = readMarkerAndPages(file)?.first

    /** A chapter's [MARKER], and how many pages it has (by their names); null if it has no marker. */
    private fun readMarkerAndPages(file: UniFile): Pair<String, Int>? = try {
        if (file.isFile) {
            file.archiveReader(context).use { reader ->
                if (reader.encrypted) return@use null
                val marker = reader.getInputStream(MARKER)?.use { it.bufferedReader().readText() } ?: return@use null
                val names = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toList() }
                marker to names.count { it != MARKER && ImageUtil.isImage(it) }
            }
        } else {
            val marker = file.findFile(MARKER)?.openInputStream()?.use { it.bufferedReader().readText() }
            marker?.let {
                it to file.listFiles().orEmpty().count { page -> page.isFile && ImageUtil.isImage(page.name) }
            }
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Garasu upscaler: couldn't read a chapter's marker" }
        null
    }

    /** Whether [marker] accounts for each of a chapter's [pages] (upscaled, or kept for good). */
    private fun accountsForAll(marker: String, pages: Int): Boolean {
        val accounted = upscaledPages(marker, pages) + keptPages(marker).keys
        return (0 until pages).all { it in accounted }
    }

    @Volatile
    private var olderChecked = false

    /**
     * Once a run of the app, over the downloaded chapters taken as upscaled: which an older version upscaled, and which
     * have pages their marker doesn't account for (a download that couldn't upscale them all), which are taken up
     * again so the background does the rest.
     */
    private suspend fun checkOlder() {
        if (olderChecked) return
        olderChecked = true
        val downloadManager = Injekt.get<DownloadManager>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val older = HashSet<Long>()
        for (manga in Injekt.get<GetFavorites>().await()) {
            if (downloadManager.getDownloadCount(manga) == 0) continue
            for (chapter in getChapters.await(manga.id)) {
                if (!isFinished(chapter.id)) continue
                val file = findChapterFile(Item(manga, chapter)) ?: continue
                val (marker, pages) = readMarkerAndPages(file) ?: continue
                if (isOlderMarker(marker)) older.add(chapter.id)
                if (!accountsForAll(marker, pages)) {
                    markFinished(chapter.id, false)
                    setSoon(chapter.id, true)
                }
            }
        }
        setOlder(older)
    }

    /**
     * Deletes the downloaded chapters an older version upscaled ([olderUpscales]) and downloads them again, so
     * they're upscaled as they arrive, as now. How many were queued.
     */
    suspend fun redownloadOlder(): Int = withIOContext {
        val downloadManager = Injekt.get<DownloadManager>()
        val downloadCache = Injekt.get<DownloadCache>()
        val getChapter = Injekt.get<GetChapter>()
        val getManga = Injekt.get<GetManga>()
        val sourceManager = Injekt.get<SourceManager>()
        var queued = 0
        for (id in mutableOlderUpscales.value) {
            removeOlder(id)
            val chapter = getChapter.await(id) ?: continue
            val manga = getManga.await(chapter.mangaId) ?: continue
            if (sourceManager.get(manga.source) !is HttpSource) continue
            val file = findChapterFile(Item(manga, chapter)) ?: continue
            if (!file.delete()) continue
            downloadCache.removeChapters(listOf(chapter), manga)
            markFinished(id, false)
            workDir(id).deleteRecursively()
            downloadManager.downloadChapters(manga, listOf(chapter))
            queued++
        }
        queued
    }

    private fun soonIds(): Set<Long> =
        prefs().getStringSet(PREF_SOON, emptySet())!!.mapNotNullTo(HashSet()) { it.toLongOrNull() }

    @Synchronized
    private fun setSoon(chapterId: Long, soon: Boolean) {
        val ids = prefs().getStringSet(PREF_SOON, emptySet())!!.toMutableSet()
        val changed = if (soon) ids.add(chapterId.toString()) else ids.remove(chapterId.toString())
        if (changed) prefs().edit().putStringSet(PREF_SOON, ids).apply()
    }

    /** Whether there are chapters to finish without a charger ([PREF_SOON]), or to look for. */
    private fun hasSoonWork(): Boolean = soonIds().isNotEmpty() || !prefs().getBoolean(PREF_SOON_FOUND, false)

    private fun isCharging(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    @Synchronized
    private fun markFinished(chapterId: Long, finished: Boolean) {
        if (finished) setSoon(chapterId, false)
        val done = prefs().getStringSet(PREF_DONE, emptySet())!!.toMutableSet()
        if (finished) done.add(chapterId.toString()) else done.remove(chapterId.toString())
        prefs().edit().putStringSet(PREF_DONE, done).apply()
        mutableUpscaledChapters.value = done.mapNotNullTo(HashSet()) { it.toLongOrNull() }
    }

    private fun workDir(chapterId: Long) = File(File(context.filesDir, WORK_DIR), chapterId.toString())

    /** The upscaled page the reader can show in place of [index] of [chapterId], while its chapter isn't done. */
    fun readyPage(chapterId: Long, index: Int): File? {
        if (!isEnabled()) return null
        return upscaledFile(workDir(chapterId), index)?.takeIf { isNoted(it) }
    }

    /** The reader's scrolling: work waits while it's true. */
    fun setScrolling(busy: Boolean) {
        scrolling.value = busy
    }

    fun isScrolling(): Boolean = scrolling.value

    /** The reader's scrolling, to follow. */
    val scrollingState: StateFlow<Boolean> get() = scrolling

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

    /** A chapter finished downloading with its pages upscaled as they arrived. */
    fun downloadedUpscaled(chapter: Chapter) {
        removeOlder(chapter.id)
        skipped.remove(chapter.id)
        workDir(chapter.id).deleteRecursively()
        markFinished(chapter.id, true)
    }

    /**
     * A chapter finished downloading (again) with pages left to upscale: they're upscaled after the one being
     * read, without waiting for a charger.
     */
    fun enqueueDownloaded(manga: Manga, chapter: Chapter) {
        removeOlder(chapter.id)
        markFinished(chapter.id, false)
        setSoon(chapter.id, true)
        skipped.remove(chapter.id)
        workDir(chapter.id).deleteRecursively()
        justDownloaded.addLast(Item(manga, chapter))
        bump()
        requestStart(force = true)
    }

    private var lastStart = 0L

    /**
     * Starts the job unless it's running (or, unless [force], was started in the last 10 seconds): now, if there
     * are chapters a download left part-way, otherwise once the device charges.
     */
    fun requestStart(force: Boolean) {
        if (!isEnabled() || isUnsupported() || isRunning) return
        val now = System.currentTimeMillis()
        if (!force && now - lastStart < 10_000) return
        lastStart = now
        GarasuUpscaleJob.start(context, anyPower = hasSoonWork())
    }

    /** How many chapters have been upscaled on this device. */
    fun finishedCount(): Int = prefs().getStringSet(PREF_DONE, emptySet())!!.size

    /** Works until there's nothing left (or it's turned off, or stopped); [status] follows the progress. */
    suspend fun run() {
        if (!isEnabled() || isUnsupported() || !GarasuPageUpscaler.canUpscale(context)) return
        // (one run at a time: the job that waits for a charger and the one that doesn't can both start)
        synchronized(this) {
            if (isRunning) return
            isRunning = true
        }
        // Without a charger only chapters a download left part-way are done; the rest wait for one
        var leftForCharger = false
        mutableStatus.update { Status(running = true, chaptersDone = it.chaptersDone) }
        try {
            if (!prefs().getBoolean(PREF_LARGE_PAGES, false)) {
                // Large pages used to be left as they were: chapters in progress try them again
                File(context.filesDir, WORK_DIR).listFiles()?.forEach { chapter ->
                    chapter.listFiles { file -> file.extension == "orig" }?.forEach { it.delete() }
                }
                prefs().edit().putBoolean(PREF_LARGE_PAGES, true).apply()
            }
            // (first: it can give the scan chapters to finish)
            checkOlder()
            if (scanned == null) scanned = ArrayDeque(scanDownloaded())
            findPartWay()

            while (currentCoroutineContext().isActive && isEnabled() && !isUnsupported()) {
                finishWaiting()
                val charging = isCharging()
                val item = next(soonOnly = !charging)
                leftForCharger = !charging && hasDeferred()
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
                } catch (e: NotNow) {
                    leftForCharger = true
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
            // A download that finished as this run ended gets a run of its own; what was left for a charger waits
            // for one
            if (justDownloaded.isNotEmpty()) {
                requestStart(force = true)
            } else if (leftForCharger && isEnabled() && !isUnsupported()) {
                GarasuUpscaleJob.start(context, anyPower = false)
            }
        }
    }

    /** Thrown from inside the work when the battery is low without a charger: the rest waits for one. */
    private class NotNow : CancellationException("Waiting for a charger")

    private fun available(chapter: Chapter) = !isFinished(chapter.id) && chapter.id !in skipped

    /**
     * The next chapter to upscale: one that just downloaded, then the others in the scan's order; [soonOnly]
     * (without a charger), only those a download left part-way ([PREF_SOON]), the others staying in the queue.
     */
    private fun next(soonOnly: Boolean): Item? {
        val soon = if (soonOnly) soonIds() else emptySet()
        val wanted = { item: Item ->
            available(item.chapter) && item.chapter.id !in toFinish && (!soonOnly || item.chapter.id in soon)
        }
        // The chapter being read is upscaled by the reader itself (GarasuLiveUpscaler), from where it is
        while (true) {
            val item = justDownloaded.pollFirst() ?: break
            if (wanted(item)) return item
        }
        val queue = scanned ?: return null
        val index = queue.indexOfFirst(wanted)
        if (index >= 0) return queue.removeAt(index)
        // (without a charger: what's left isn't for now)
        if (!soonOnly) queue.clear()
        return null
    }

    /** Whether chapters are left in the queue for a charger. */
    private fun hasDeferred(): Boolean =
        scanned?.any { available(it.chapter) && it.chapter.id !in toFinish } == true

    /**
     * Once: the downloaded chapters a download left part-way before they were noted as such ([PREF_SOON]): those
     * with a marker that isn't done.
     */
    private fun findPartWay() {
        if (prefs().getBoolean(PREF_SOON_FOUND, false)) return
        scanned?.forEach { item ->
            val file = findChapterFile(item) ?: return@forEach
            if (readMarker(file) != null) setSoon(item.chapter.id, true)
        }
        prefs().edit().putBoolean(PREF_SOON_FOUND, true).apply()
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

    /**
     * The chapter's pages, numbered as the reader numbers them (DownloadPageLoader), with those its marker accounts
     * for; null if it can't be read.
     */
    private fun openPages(file: UniFile): ChapterPages? {
        if (file.isFile) {
            val reader = file.archiveReader(context)
            if (reader.encrypted) {
                reader.close()
                return null
            }
            val names = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toList() }
            val images = names
                .filter { name -> name != MARKER && ImageUtil.isImage(name) { reader.getInputStream(name)!! } }
                .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
            val open = { name: String -> reader.getInputStream(name)!! }
            val marker = if (MARKER in names) {
                reader.getInputStream(MARKER)?.use { it.readBytes().decodeToString() }
            } else {
                null
            }
            return ChapterPages(images, open, { reader.close() }, accountedFor(marker, images, open))
        }
        val all = file.listFiles().orEmpty()
        val files = all
            .filter { it.isFile && it.name != MARKER && ImageUtil.isImage(it.name) { it.openInputStream() } }
            .sortedBy { it.name }
        val byName = files.associateBy { it.name.orEmpty() }
        val names = files.map { it.name.orEmpty() }
        val open = { name: String -> byName.getValue(name).openInputStream() }
        val marker = all.firstOrNull { it.name == MARKER }?.openInputStream()?.use { it.readBytes().decodeToString() }
        return ChapterPages(names, open, {}, accountedFor(marker, names, open))
    }

    /**
     * The pages [marker] accounts for: those it lists as upscaled, or as kept for good. A page it doesn't list that's
     * already as wide as its upscaled pages counts as upscaled too, so it isn't upscaled twice (a download that went
     * on after the app restarted, before downloads noted their pages on disk, left such pages unlisted).
     */
    private fun accountedFor(marker: String?, images: List<String>, open: (String) -> InputStream): Map<Int, Done> {
        marker ?: return emptyMap()
        val upscaled = upscaledPages(marker, images.size).filter { it in images.indices }
        val on = upscaledOn(marker)
        val bits = upscaledBits(marker)
        val done = HashMap<Int, Done>()
        upscaled.forEach { done[it] = Done(upscaled = true, on = on[it], bits = bits[it]) }
        keptPages(marker).forEach { (index, reason) ->
            if (index in images.indices && index !in done) done[index] = Done(upscaled = false, kept = reason)
        }
        val missing = images.indices.filter { it !in done }
        val upscaledWidth = upscaled.firstOrNull()?.let { widthOf(open, images[it]) }
        if (missing.isNotEmpty() && upscaledWidth != null) {
            missing.forEach { index ->
                val width = widthOf(open, images[index]) ?: return@forEach
                if (width * 10 >= upscaledWidth * 9) done[index] = Done(upscaled = true, inferred = true)
            }
        }
        return done
    }

    private fun widthOf(open: (String) -> InputStream, name: String): Int? = try {
        open(name).use { stream ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(stream, null, bounds)
            bounds.outWidth.takeIf { it > 0 }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Whether an upscaled work page says where it was upscaled: Real-ESRGAN's pages do. One that doesn't is from a
     * build before that (Anime4K's, or the GPU sharpening's), and is upscaled again.
     */
    private fun isNoted(file: File) = GarasuPageUpscaler.acceleratorOf(file) != null

    private fun isPageDone(dir: File, index: Int) =
        File(dir, "$index.orig").exists() || upscaledFile(dir, index)?.let { isNoted(it) } == true

    private suspend fun upscaleChapter(item: Item) {
        val file = findChapterFile(item)
        if (file == null) {
            workDir(item.chapter.id).deleteRecursively()
            skipped.add(item.chapter.id)
            setSoon(item.chapter.id, false)
            return
        }
        val pages = openPages(file)
        if (pages == null) {
            skipped.add(item.chapter.id)
            setSoon(item.chapter.id, false)
            return
        }
        try {
            val total = pages.names.size
            if (total == 0) {
                skipped.add(item.chapter.id)
                return
            }
            if (pages.done.size >= total && pages.done.values.none { it.inferred }) {
                // Already upscaled (its marker accounts for every page): by an older version, if it doesn't say where
                markFinished(item.chapter.id, true)
                if (readMarker(file)?.let(::isOlderMarker) == true) {
                    setOlder(mutableOlderUpscales.value + item.chapter.id)
                }
                workDir(item.chapter.id).deleteRecursively()
                return
            }
            val dir = workDir(item.chapter.id)
            dir.mkdirs()
            val totalFile = File(dir, TOTAL_FILE)
            if (totalFile.readTextOrNull()?.toIntOrNull() != total) {
                // New, or the chapter changed since: start over
                dir.listFiles()?.forEach { it.delete() }
                totalFile.writeText(total.toString())
            }

            // (pages its marker accounts for stay as they are; the rest are upscaled here)
            val isDone = { index: Int -> index in pages.done || isPageDone(dir, index) }
            while (true) {
                val index = (0 until total).firstOrNull { !isDone(it) } ?: break
                val doneCount = (0 until total).count(isDone)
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
        // An older build's page (WebP is found before JPEG)
        File(dir, "$index.webp").delete()
        val bytes = pages.open(pages.names[index]).use { it.readBytes() }
        val temp = File(dir, "$index.jpg.tmp")
        var how: GarasuPageUpscaler.How? = null
        var why: GarasuPageUpscaler.Kept? = null
        val result = GarasuPageUpscaler.upscaleToJpeg(
            context = context,
            bytes = bytes,
            priority = GarasuPageUpscaler.Priority.Background,
            beforeBand = { waitUntilAllowed() },
            onUpscaled = { how = it },
            onKept = { why = it },
        ) { temp.outputStream() }
        when (result) {
            GarasuPageUpscaler.Result.Upscaled -> {
                val file = File(dir, "$index.jpg")
                if (temp.renameTo(file)) {
                    how?.let { GarasuPageUpscaler.noteUpscale(file, it) }
                } else {
                    temp.delete()
                    File(dir, "$index.orig").writeText(GarasuPageUpscaler.Kept.Failed.tag)
                }
            }
            GarasuPageUpscaler.Result.Kept -> {
                // (why: one kept for good is noted in the marker; another is tried again in a later run)
                temp.delete()
                File(dir, "$index.orig").writeText((why ?: GarasuPageUpscaler.Kept.Failed).tag)
            }
            GarasuPageUpscaler.Result.Broken -> {
                temp.delete()
                prefs().edit().putBoolean(PREF_UNSUPPORTED, true).apply()
                mutableStatus.update { it.copy(unsupported = true) }
                return false
            }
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
                // (low without a charger: the rest waits for one)
                Pause.Battery -> throw NotNow()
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
                val on = mutableMapOf<Int, GarasuNpu.Accelerator>()
                val bits = mutableMapOf<Int, Int>()
                val kept = mutableMapOf<Int, String>()
                ZipWriter(context, temp).use { zip ->
                    for (name in everything) {
                        // (the old marker gives way to the new one)
                        if (name == MARKER) continue
                        val index = pages.names.indexOf(name)
                        // A page its marker accounted for stays as it is, and stays in the marker
                        val done = if (index >= 0) pages.done[index] else null
                        if (done != null) {
                            if (done.upscaled) {
                                upscaledPages += index
                                done.on?.let { on[index] = it }
                                done.bits?.let { bits[index] = it }
                            }
                            done.kept?.let { kept[index] = it }
                            zip.write(open(name).use { it.readBytes() }, name)
                            continue
                        }
                        val upscaled = if (index >= 0) upscaledFile(dir, index) else null
                        if (index >= 0 && upscaled == null && !File(dir, "$index.orig").exists()) return null
                        if (upscaled != null) {
                            upscaledPages += index
                            GarasuPageUpscaler.acceleratorOf(upscaled)?.let { on[index] = it }
                            GarasuPageUpscaler.bitsOf(upscaled)?.let { bits[index] = it }
                            val newName = name.substringBeforeLast('.') + "." + upscaled.extension
                            val unique = newName == name || newName !in everything
                            zip.write(upscaled.readBytes(), if (unique) newName else name)
                        } else {
                            // Kept for good: noted, so it isn't tried again
                            if (index >= 0) {
                                val why = GarasuPageUpscaler.Kept.of(File(dir, "$index.orig").readTextOrNull()?.trim())
                                if (why?.lasting == true) kept[index] = why.tag
                            }
                            zip.write(open(name).use { it.readBytes() }, name)
                        }
                    }
                    zip.write(markerText(upscaledPages, on, bits, kept).toByteArray(), MARKER)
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
