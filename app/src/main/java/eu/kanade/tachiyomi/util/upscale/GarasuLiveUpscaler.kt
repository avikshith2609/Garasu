package eu.kanade.tachiyomi.util.upscale

import android.app.Application
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

// KMK -->
/**
 * Garasu: upscales pages while reading, for chapters that aren't upscaled already (read online, or downloaded
 * before upscaling was on). When a page becomes the current one, the next [AHEAD] pages are upscaled into the
 * app's cache, so they're usually ready before they come into view.
 *
 * A page that isn't ready when it loads (skipped to, or scrolled to faster than pages are upscaled) goes first. Where
 * pages use a slower model than the 8-bit one, it's upscaled first with the quick engine (the 8-bit model), shown,
 * and then upscaled again with the page model, which takes its place once the reader stops scrolling
 * ([ReaderPage.garasuUpgrade]); now that pages use the 8-bit model, there's no quick engine and pages are done once.
 *
 * Lessons from the earlier live sharpening, whose scrolling was choppy: a page is never swapped while the reader
 * scrolls, and work nobody is waiting for steps aside between bands while it does. Pages are JPEGs, which the
 * reader decodes faster than WebP.
 */
object GarasuLiveUpscaler {

    private const val AHEAD = 3
    private const val DIR = "garasu_live"

    private class Job(
        val work: Deferred<File?>,
        val awaited: AtomicBoolean,
        val quick: Boolean,
        /** It has the upscaler (its first band started). */
        val started: AtomicBoolean,
    )

    private val context: Application by lazy { Injekt.get<Application>() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Pages showing their quick version, by their key, until their 16-bit one takes its place. */
    private val showingQuick = ConcurrentHashMap<String, ReaderPage>()

    @Volatile
    private var currentChapter: Long? = null

    @Volatile
    private var previousChapter: Long? = null

    private fun root() = File(context.cacheDir, DIR)

    /**
     * The pages each engine (model and accelerator) upscaled are kept apart, so a page another one upscaled
     * (Anime4K in builds before Real-ESRGAN, or another model) is never shown as this one's. So are the pages of
     * each version of a model, and each saved quality: after an update that trained the model again, or a change of
     * Settings → Downloads → Saved quality, pages read before are upscaled again, not shown as they were.
     */
    private fun engineDir(quick: Boolean = false): File =
        File(root(), GarasuPageUpscaler.outputName(context, quick) ?: if (quick) "none-quick" else "none")

    private fun dir(chapterId: Long, quick: Boolean = false) = File(engineDir(quick), chapterId.toString())

    private fun file(chapterId: Long, index: Int, quick: Boolean = false) = File(dir(chapterId, quick), "$index.jpg")

    private fun key(chapterId: Long, index: Int, quick: Boolean = false) =
        (if (quick) "quick/" else "") + "$chapterId/$index"

    /** Whether this page should be upscaled here (not upscaled already, and upscaling is on and works). */
    private fun wanted(page: ReaderPage): Boolean {
        if (page is InsertPage || page.garasuAtSource) return false
        val chapterId = page.chapter.chapter.id ?: return false
        if (GarasuChapterUpscaler.readyPage(chapterId, page.index) != null) return false
        return GarasuPageUpscaler.canUpscale(context)
    }

    /**
     * For the page holders, when a page loads: the upscaled page (the 16-bit one if it's ready, otherwise the quick
     * one, made now if need be); null to show the original.
     */
    suspend fun open(page: ReaderPage): (() -> InputStream)? {
        if (!wanted(page)) return null
        val chapterId = page.chapter.chapter.id ?: return null
        val shown = file(chapterId, page.index).takeIf { it.isFile } ?: upscaleNow(page, chapterId)
        if (shown == null) {
            page.garasuUpscaled.value = false
            return null
        }
        if (shown == file(chapterId, page.index, quick = true)) {
            showingQuick[key(chapterId, page.index)] = page
        } else {
            showingQuick.remove(key(chapterId, page.index))
        }
        page.garasuUpscaledOn.value = GarasuPageUpscaler.acceleratorOf(shown)
        page.garasuUpscaledBits.value = GarasuPageUpscaler.bitsOf(shown)
        page.garasuUpscaled.value = true
        return { shown.inputStream() }
    }

    /**
     * [page], wanted now and not ready: its own job if that's already upscaling it, otherwise the quick version
     * (everything else waits for it), with the 16-bit one to follow.
     */
    private suspend fun upscaleNow(page: ReaderPage, chapterId: Long): File? {
        val own = jobs[key(chapterId, page.index)]
        val quick = GarasuPageUpscaler.quickEngineName(context) != null && own?.started?.get() != true
        if (!quick) return awaitJob(own ?: jobFor(page, now = true))
        val quickFile = file(chapterId, page.index, quick = true)
        if (!quickFile.isFile) {
            dropWaitingJobs()
            awaitJob(jobFor(page, quick = true)) ?: return null
        }
        // Its 16-bit version next (it takes this one's place when it's ready), then those of the other pages showing
        // their quick versions (that work stopped for this one)
        jobFor(page)
        showingQuick.values.filter { it !== page }.forEach { jobFor(it) }
        return quickFile.takeIf { it.isFile }
    }

    private suspend fun awaitJob(job: Job?): File? {
        job ?: return null
        job.awaited.set(true)
        return try {
            job.work.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    /** Stops the work nobody is waiting for (the pages ahead, and pages' 16-bit versions): it's made again later. */
    private fun dropWaitingJobs() {
        jobs.entries.removeAll { (_, job) ->
            val drop = !job.awaited.get() && !job.work.isCompleted
            if (drop) job.work.cancel()
            drop
        }
    }

    /**
     * [current] of [pages] is the page being read: gets it (if it's showing its quick version) and the next pages
     * ready in 16 bits, and drops work that's behind.
     */
    fun prefetch(pages: List<ReaderPage>, current: Int) {
        val chapterId = pages.getOrNull(current)?.chapter?.chapter?.id ?: return
        if (chapterId != currentChapter) {
            previousChapter = currentChapter
            currentChapter = chapterId
            trimCache()
        }
        if (!GarasuPageUpscaler.canUpscale(context)) return

        for (index in current..minOf(pages.lastIndex, current + AHEAD)) {
            val page = pages[index]
            if (page.status != Page.State.Ready || page.stream == null || !wanted(page)) continue
            if (file(chapterId, index).isFile) continue
            // (the page being read is upscaled when it loads; here only its 16-bit version, if it shows the quick one)
            if (index == current && !file(chapterId, index, quick = true).isFile) continue
            jobFor(page)
        }
        // Pages left behind (or of another chapter) that nobody waits for aren't needed now
        val keep = (current - 1..current + AHEAD + 1).map { key(chapterId, it) }.toSet()
        jobs.entries.removeAll { (key, job) ->
            val drop = key !in keep && !job.awaited.get() && !job.work.isCompleted
            if (drop) job.work.cancel()
            drop
        }
    }

    /** [now]: a page on screen waits for it (a quick version always is). */
    private fun jobFor(page: ReaderPage, quick: Boolean = false, now: Boolean = quick): Job? {
        val chapterId = page.chapter.chapter.id ?: return null
        val key = key(chapterId, page.index, quick)
        val job = jobs.computeIfAbsent(key) {
            // (a page on screen waits for it from the start; a quick version is only made for one)
            val awaited = AtomicBoolean(now)
            val started = AtomicBoolean(false)
            lateinit var created: Job
            created = Job(
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        upscale(page, chapterId, awaited, started, quick, now)
                    } finally {
                        // (only this job: a cancelled one can end after another took its place)
                        jobs.remove(key, created)
                    }
                },
                awaited,
                quick,
                started,
            )
            created
        }
        // Started once it's in the map, so finishing removes it from there
        job.work.start()
        return job
    }

    private suspend fun upscale(
        page: ReaderPage,
        chapterId: Long,
        awaited: AtomicBoolean,
        started: AtomicBoolean,
        quick: Boolean,
        now: Boolean,
    ): File? {
        try {
            val stream = page.stream ?: return null
            val bytes = stream().use { it.readBytes() }
            val dir = dir(chapterId, quick)
            dir.mkdirs()
            val file = file(chapterId, page.index, quick)
            val temp = File(dir, "${page.index}.jpg.tmp")
            var how: GarasuPageUpscaler.How? = null
            val result = GarasuPageUpscaler.upscaleToJpeg(
                context = context,
                bytes = bytes,
                // A page on screen goes before everything; the pages ahead before downloads and the background
                priority = if (now) GarasuPageUpscaler.Priority.Now else GarasuPageUpscaler.Priority.Reader,
                // Work nobody waits for yet steps aside while the reader scrolls
                yieldToReader = { !awaited.get() },
                beforeBand = { started.set(true) },
                onUpscaled = { how = it },
                quick = quick,
            ) { temp.outputStream() }
            if (result != GarasuPageUpscaler.Result.Upscaled || !temp.renameTo(file)) {
                temp.delete()
                return null
            }
            how?.let { GarasuPageUpscaler.noteUpscale(file, it) }
            // A page showing its quick version takes this one (its holder swaps it when the reader isn't scrolling)
            if (!quick && showingQuick.remove(key(chapterId, page.index)) != null) page.garasuUpgrade.update { it + 1 }
            return file
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't upscale page ${page.index} while reading" }
            return null
        }
    }

    /** Keeps the pages of the chapter being read and the one before (both engines'); the rest of the cache goes. */
    private fun trimCache() {
        val chapters = setOfNotNull(currentChapter, previousChapter)
        showingQuick.entries.removeAll { (_, page) -> page.chapter.chapter.id !in chapters }
        val engines = setOf(engineDir(), engineDir(quick = true))
        root().listFiles()?.forEach { if (it !in engines) it.deleteRecursively() }
        val keep = chapters.map { it.toString() }.toSet()
        engines.forEach { engine ->
            engine.listFiles()?.forEach { dir ->
                if (dir.name !in keep) dir.deleteRecursively()
            }
        }
    }
}
// KMK <--
