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
 * app's cache, so they're usually ready before they come into view; a page that isn't is upscaled when it loads.
 *
 * Lessons from the earlier live sharpening, whose scrolling was choppy: a page is never swapped while it's on
 * screen (the holder shows whatever it got when the page loaded), the work is a light network in small bands,
 * and work nobody is waiting for steps aside between bands while the reader scrolls. Pages are JPEGs, which the
 * reader decodes faster than WebP.
 */
object GarasuLiveUpscaler {

    private const val AHEAD = 3
    private const val DIR = "garasu_live"

    private class Job(val work: Deferred<File?>, val awaited: AtomicBoolean)

    private val context: Application by lazy { Injekt.get<Application>() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var currentChapter: Long? = null

    @Volatile
    private var previousChapter: Long? = null

    /**
     * The pages each engine (model and accelerator) upscaled are kept apart, so a page another one upscaled
     * (Anime4K in builds before Real-ESRGAN, or another model) is never shown as this one's.
     */
    private fun engineDir() = File(File(context.cacheDir, DIR), GarasuPageUpscaler.engineName(context) ?: "none")

    private fun dir(chapterId: Long) = File(engineDir(), chapterId.toString())

    private fun file(chapterId: Long, index: Int) = File(dir(chapterId), "$index.jpg")

    private fun key(chapterId: Long, index: Int) = "$chapterId/$index"

    /** Whether this page should be upscaled here (not upscaled already, and upscaling is on and works). */
    private fun wanted(page: ReaderPage): Boolean {
        if (page is InsertPage || page.garasuAtSource) return false
        val chapterId = page.chapter.chapter.id ?: return false
        if (GarasuChapterUpscaler.readyPage(chapterId, page.index) != null) return false
        return GarasuPageUpscaler.canUpscale(context)
    }

    /**
     * For the page holders, when a page loads: the upscaled page, waiting for it if it's on its way or upscaling
     * it now; null to show the original.
     */
    suspend fun open(page: ReaderPage): (() -> InputStream)? {
        if (!wanted(page)) return null
        val chapterId = page.chapter.chapter.id ?: return null
        val file = file(chapterId, page.index)
        if (!file.isFile) {
            val job = jobFor(page) ?: return null
            job.awaited.set(true)
            val made = try {
                job.work.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
            if (made == null) {
                page.garasuUpscaled.value = false
                return null
            }
        }
        page.garasuUpscaledOn.value = GarasuPageUpscaler.acceleratorOf(file)
        page.garasuUpscaled.value = true
        return { file.inputStream() }
    }

    /** [current] of [pages] is the page being read: gets the next pages ready, and drops work that's behind. */
    fun prefetch(pages: List<ReaderPage>, current: Int) {
        val chapterId = pages.getOrNull(current)?.chapter?.chapter?.id ?: return
        if (chapterId != currentChapter) {
            previousChapter = currentChapter
            currentChapter = chapterId
            trimCache()
        }
        if (!GarasuPageUpscaler.canUpscale(context)) return

        for (index in current + 1..minOf(pages.lastIndex, current + AHEAD)) {
            val page = pages[index]
            if (page.status != Page.State.Ready || page.stream == null || !wanted(page)) continue
            if (file(chapterId, index).isFile) continue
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

    private fun jobFor(page: ReaderPage): Job? {
        val chapterId = page.chapter.chapter.id ?: return null
        val key = key(chapterId, page.index)
        val job = jobs.computeIfAbsent(key) {
            val awaited = AtomicBoolean(false)
            Job(scope.async(start = CoroutineStart.LAZY) { upscale(page, chapterId, awaited) }, awaited)
        }
        // Started once it's in the map, so finishing removes it from there
        job.work.start()
        return job
    }

    private suspend fun upscale(page: ReaderPage, chapterId: Long, awaited: AtomicBoolean): File? {
        try {
            val stream = page.stream ?: return null
            val bytes = stream().use { it.readBytes() }
            val dir = dir(chapterId)
            dir.mkdirs()
            val file = file(chapterId, page.index)
            val temp = File(dir, "${page.index}.jpg.tmp")
            var on: GarasuNpu.Accelerator? = null
            val result = GarasuPageUpscaler.upscaleToJpeg(
                context = context,
                bytes = bytes,
                priority = GarasuPageUpscaler.Priority.Reader,
                // Work nobody waits for yet steps aside while the reader scrolls
                yieldToReader = { !awaited.get() },
                onUpscaled = { on = it },
            ) { temp.outputStream() }
            if (result != GarasuPageUpscaler.Result.Upscaled || !temp.renameTo(file)) {
                temp.delete()
                return null
            }
            on?.let { GarasuPageUpscaler.noteAccelerator(file, it) }
            return file
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't upscale page ${page.index} while reading" }
            return null
        } finally {
            jobs.remove(key(chapterId, page.index))
        }
    }

    /**
     * Keeps this engine's pages of the chapter being read and the one before; the rest of the cache goes (other
     * engines' pages, and the chapter folders older builds kept right in the cache's folder).
     */
    private fun trimCache() {
        val engine = engineDir()
        File(context.cacheDir, DIR).listFiles()?.forEach { if (it != engine) it.deleteRecursively() }
        val keep = setOfNotNull(currentChapter, previousChapter).map { it.toString() }.toSet()
        engine.listFiles()?.forEach { dir ->
            if (dir.name !in keep) dir.deleteRecursively()
        }
    }
}
// KMK <--
