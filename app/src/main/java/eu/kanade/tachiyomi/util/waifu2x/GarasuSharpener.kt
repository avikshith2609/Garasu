package eu.kanade.tachiyomi.util.waifu2x

import android.app.Application
import android.content.Context
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

// KMK -->
/**
 * Sharpens whole chapters ahead of reading, so the reader never sharpens or swaps a page while it
 * scrolls. Downloaded (and local) chapters only: they're done right after they download, and when the
 * reader opens one that isn't ready, it waits behind a progress screen ([readerProgress]) unless told to
 * read now. The next chapter is then done in the background.
 *
 * Work in the background pauses while the reader scrolls (between pages, and between GPU tiles).
 */
object GarasuSharpener {

    /** The chapter the reader opened, while it's being sharpened. [waiting]: the reader shows the progress. */
    data class ReaderProgress(val chapterId: Long, val done: Int, val total: Int, val waiting: Boolean)

    /** How the last chapter went, for the settings. */
    data class Summary(
        val made: Int,
        val averageMillis: Long,
        val onNpu: Boolean,
        val looksWrong: Int,
        val tooLarge: Int,
        val failed: Int,
    )

    private class BackgroundChapter(val manga: Manga, val chapter: Chapter, val source: Source)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val mutableReaderProgress = MutableStateFlow<ReaderProgress?>(null)
    val readerProgress: StateFlow<ReaderProgress?> = mutableReaderProgress.asStateFlow()

    private val mutableLastSummary = MutableStateFlow<Summary?>(null)
    val lastSummary: StateFlow<Summary?> = mutableLastSummary.asStateFlow()

    private val mutableRefreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The reader shows its pages again (now sharpened) when this emits. */
    val refreshes: SharedFlow<Unit> = mutableRefreshes.asSharedFlow()

    private val scrolling = MutableStateFlow(false)

    /** The chapter the reader is having sharpened: it goes before the background work. */
    private val readerChapter = MutableStateFlow<Long?>(null)

    private var readerJob: Job? = null

    private val background = Channel<BackgroundChapter>(Channel.UNLIMITED)
    private val queued = ConcurrentHashMap.newKeySet<Long>()

    init {
        scope.launch {
            for (item in background) {
                try {
                    runBackground(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.WARN, e) { "Garasu sharpener: chapter ${item.chapter.id} stopped" }
                } finally {
                    queued.remove(item.chapter.id)
                }
            }
        }
    }

    /** The reader's scrolling: background work waits while it's true. */
    fun setScrolling(busy: Boolean) {
        if (scrolling.value == busy) return
        scrolling.value = busy
        // The native library isn't touched (loaded) unless the sharpening ran
        if (GarasuUpscaler.isInUse) Waifu2x.setUiBusy(busy)
    }

    /**
     * The reader opened a downloaded or local chapter: sharpens what's missing, with the reader waiting
     * (a progress screen) until [readNow]. [onDone] runs once the chapter is ready.
     */
    fun prepareForReader(context: Context, chapterId: Long, pages: List<ReaderPage>, onDone: () -> Unit) {
        readerJob?.cancel()
        mutableReaderProgress.value = null
        readerJob = scope.launch {
            readerChapter.value = chapterId
            try {
                val streams = pages.map { it.stream ?: return@launch }
                if (!GarasuUpscaler.prepareModel(context)) return@launch
                val missing = streams.filterNot { GarasuUpscaler.isDone(context, it.bytes()) }
                if (missing.isEmpty()) {
                    onDone()
                    return@launch
                }
                mutableReaderProgress.value = ReaderProgress(chapterId, pages.size - missing.size, pages.size, true)
                val tally = Tally()
                for (stream in missing) {
                    // Once the reader reads on, it's background work: it waits while the reader scrolls
                    if (mutableReaderProgress.value?.waiting != true) scrolling.first { !it }
                    tally += GarasuUpscaler.sharpen(context, stream.bytes())
                    mutableReaderProgress.update { it?.copy(done = it.done + 1) }
                }
                tally.summary()?.let { mutableLastSummary.value = it }
                val waited = mutableReaderProgress.value?.waiting == true
                mutableReaderProgress.value = null
                // The pages on screen were shown as they were: show them sharpened
                if (waited) mutableRefreshes.tryEmit(Unit)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Garasu sharpener: chapter $chapterId stopped" }
            } finally {
                mutableReaderProgress.update { if (it?.chapterId == chapterId) null else it }
                readerChapter.compareAndSet(chapterId, null)
            }
        }
    }

    /** The reader stops waiting: the rest of the chapter is sharpened in the background. */
    fun readNow() {
        mutableReaderProgress.update { it?.copy(waiting = false) }
    }

    /** The reader closed. */
    fun stopReader() {
        readerJob?.cancel()
        readerJob = null
        mutableReaderProgress.value = null
        setScrolling(false)
    }

    /** Sharpens a downloaded chapter in the background (after it downloads, or the one after the one read). */
    fun enqueueDownloaded(manga: Manga, chapter: Chapter, source: Source) {
        if (!GarasuUpscaler.isEnabled()) return
        if (!queued.add(chapter.id)) return
        background.trySend(BackgroundChapter(manga, chapter, source))
    }

    private suspend fun runBackground(item: BackgroundChapter) {
        if (!GarasuUpscaler.isEnabled()) return
        val context = Injekt.get<Application>()
        val loader = DownloadPageLoader(
            ReaderChapter(item.chapter.toDbChapter()),
            item.manga,
            item.source,
            Injekt.get<DownloadManager>(),
            Injekt.get<DownloadProvider>(),
        )
        try {
            val pages = loader.getPages()
            if (pages.isEmpty() || !GarasuUpscaler.prepareModel(context)) return
            val tally = Tally()
            for (page in pages) {
                val stream = page.stream ?: continue
                // The chapter being read goes first, and nothing runs while the reader scrolls
                readerChapter.first { it == null || it == item.chapter.id }
                scrolling.first { !it }
                val bytes = stream.bytes()
                if (GarasuUpscaler.isDone(context, bytes)) continue
                tally += GarasuUpscaler.sharpen(context, bytes)
            }
            tally.summary()?.let { mutableLastSummary.value = it }
        } finally {
            loader.recycle()
        }
    }

    private fun (() -> InputStream).bytes(): ByteArray = invoke().use { it.readBytes() }

    private class Tally {
        private var made = 0
        private var millis = 0L
        private var onNpu = false
        private var looksWrong = 0
        private var tooLarge = 0
        private var failed = 0

        operator fun plusAssign(result: GarasuUpscaler.Result) {
            when (result.outcome) {
                GarasuUpscaler.Outcome.Made -> {
                    made++
                    millis += result.millis
                    onNpu = result.onNpu
                }
                GarasuUpscaler.Outcome.LooksWrong -> looksWrong++
                GarasuUpscaler.Outcome.TooLarge -> tooLarge++
                GarasuUpscaler.Outcome.Failed -> failed++
                GarasuUpscaler.Outcome.Ready -> {}
            }
        }

        fun summary(): Summary? {
            if (made + looksWrong + tooLarge + failed == 0) return null
            return Summary(made, if (made > 0) millis / made else 0, onNpu, looksWrong, tooLarge, failed)
        }
    }
}
// KMK <--
