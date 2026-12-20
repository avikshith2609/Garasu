package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.upscale.GarasuChapterUpscaler
import eu.kanade.tachiyomi.util.upscale.GarasuPageUpscaler
import mihon.core.archive.archiveReader
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.injectLazy

/**
 * Loader used to load a chapter from the downloaded chapters.
 */
internal class DownloadPageLoader(
    private val chapter: ReaderChapter,
    private val manga: Manga,
    private val source: Source,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
) : PageLoader() {

    private val context: Application by injectLazy()

    private var archivePageLoader: ArchivePageLoader? = null

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val dbChapter = chapter.chapter
        val chapterPath = downloadProvider.findChapterDir(
            dbChapter.name,
            dbChapter.scanlator,
            dbChapter.url,
            // SY -->
            manga.ogTitle,
            // SY <--
            source,
        )
        /* KMK --> */ val pages = /* KMK <-- */ if (chapterPath?.isFile == true) {
            getPagesFromArchive(chapterPath)
        } else {
            getPagesFromDirectory()
        }
        // KMK -->
        return pages.withUpscaledPages(chapterPath)
        // KMK <--
    }

    // KMK -->
    /**
     * Garasu: while the chapter is being upscaled, a page that's done is read from the upscaler's files instead.
     * The choice is made when the page loads, so a page on screen never changes. Each page says whether it's
     * upscaled (for the reader's badge): an upscaled chapter lists its upscaled pages in its marker.
     */
    private fun List<ReaderPage>.withUpscaledPages(chapterPath: UniFile?): List<ReaderPage> {
        val marker = try {
            when {
                chapterPath == null -> null
                chapterPath.isFile -> chapterPath.archiveReader(context).use { reader ->
                    reader.getInputStream(GarasuChapterUpscaler.MARKER)?.use { it.readBytes().decodeToString() }
                }
                else -> chapterPath.findFile(GarasuChapterUpscaler.MARKER)
                    ?.openInputStream()
                    ?.use { it.readBytes().decodeToString() }
            }
        } catch (e: Exception) {
            null
        }
        if (marker != null) {
            val upscaled = GarasuChapterUpscaler.upscaledPages(marker, size)
            val on = GarasuChapterUpscaler.upscaledOn(marker)
            val bits = GarasuChapterUpscaler.upscaledBits(marker)
            val kept = GarasuChapterUpscaler.keptPages(marker)
            val chapterId = chapter.chapter.id
            forEach { page ->
                page.garasuAtSource = true
                page.garasuUpscaledOn.value = on[page.index]
                page.garasuUpscaledBits.value = bits[page.index]
                page.garasuUpscaled.value = page.index in upscaled
                page.garasuKept.value = kept[page.index]
                // A page its marker doesn't account for yet (its download couldn't upscale it) is upscaled in the
                // background: shown upscaled once that's ready
                if (page.index in upscaled || page.index in kept || chapterId == null) return@forEach
                val original = page.stream ?: return@forEach
                page.stream = {
                    val ready = GarasuChapterUpscaler.readyPage(chapterId, page.index)
                    if (ready != null) {
                        page.garasuUpscaledOn.value = GarasuPageUpscaler.acceleratorOf(ready)
                        page.garasuUpscaledBits.value = GarasuPageUpscaler.bitsOf(ready)
                        page.garasuUpscaled.value = true
                    }
                    ready?.inputStream() ?: original()
                }
            }
            return this
        }

        val chapterId = chapter.chapter.id ?: return this
        forEach { page ->
            val original = page.stream ?: return@forEach
            page.stream = {
                val ready = GarasuChapterUpscaler.readyPage(chapterId, page.index)
                page.garasuUpscaledOn.value = ready?.let { GarasuPageUpscaler.acceleratorOf(it) }
                page.garasuUpscaledBits.value = ready?.let { GarasuPageUpscaler.bitsOf(it) }
                page.garasuUpscaled.value = if (GarasuChapterUpscaler.isEnabled()) ready != null else null
                ready?.inputStream() ?: original()
            }
        }
        return this
    }
    // KMK <--

    override fun recycle() {
        super.recycle()
        archivePageLoader?.recycle()
    }

    private suspend fun getPagesFromArchive(file: UniFile): List<ReaderPage> {
        val loader = ArchivePageLoader(file.archiveReader(context)).also { archivePageLoader = it }
        return loader.getPages()
    }

    private fun getPagesFromDirectory(): List<ReaderPage> {
        val pages = downloadManager.buildPageList(source, manga, chapter.chapter.toDomainChapter()!!)
        return pages.map { page ->
            ReaderPage(page.index, page.url, page.imageUrl) {
                context.contentResolver.openInputStream(page.uri ?: Uri.EMPTY)!!
            }.apply {
                status = Page.State.Ready
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        archivePageLoader?.loadPage(page)
    }
}
