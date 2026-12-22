package eu.kanade.tachiyomi.ui.download

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.GarasuDownloadRelinker
import eu.kanade.tachiyomi.util.upscale.GarasuChapterUpscaler
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
/**
 * Garasu's "On device" downloads: every library entry with downloaded chapters, how many, how much room they
 * take, and how many of them are upscaled. A chapter counts when it's one of the entry's chapters (as its page
 * shows it); files in the entry's folder that aren't (left by a source that changed its chapters) are counted
 * apart, and are given back to their chapter where they can be ([GarasuDownloadRelinker]).
 */
class DownloadedMangaScreenModel(
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
) : StateScreenModel<DownloadedMangaScreenModel.State>(State()) {

    init {
        // Downloads whose chapter the source changed go back to it (and away, if they're read and Delete after
        // reading says so)
        screenModelScope.launchIO { GarasuDownloadRelinker.relinkAll() }
        screenModelScope.launchIO {
            combine(getLibraryManga.subscribe(), downloadCache.changes) { library, _ -> library }
                .collectLatest { library ->
                    val items = library
                        .map { it.manga }
                        .distinctBy { it.id }
                        .mapNotNull { manga ->
                            val count = downloadManager.getDownloadCount(manga)
                            if (count == 0) return@mapNotNull null
                            val chapters = getChaptersByMangaId.await(manga.id).count { isDownloaded(manga, it) }
                            Item(
                                manga = manga,
                                chapterCount = chapters,
                                otherCount = (count - chapters).coerceAtLeast(0),
                                otherName = if (chapters == 0 && count == 1) {
                                    downloadCache.garasuChapterDirNames(manga).singleOrNull()
                                        ?.let(GarasuDownloadRelinker::shownName)
                                } else {
                                    null
                                },
                                sizeBytes = null,
                            )
                        }
                        .sortedBy { it.manga.title.lowercase() }
                    mutableState.update { state ->
                        // Keep sizes (and upscaled counts) already known while they're worked out again
                        val known = state.items.associateBy { it.manga.id }
                        state.copy(
                            isLoading = false,
                            items = items.map {
                                it.copy(
                                    sizeBytes = known[it.manga.id]?.sizeBytes,
                                    upscaledCount = known[it.manga.id]?.upscaledCount ?: 0,
                                )
                            }.toImmutableList(),
                        )
                    }

                    // (only now, with the downloads known, can those that aren't a chapter's be looked at)
                    if (items.any { it.otherCount > 0 }) {
                        screenModelScope.launchIO { GarasuDownloadRelinker.relinkAll() }
                    }

                    // Sizes one by one: reading folders can be slow (SD cards, storage access framework)
                    items.forEach { item ->
                        val size = folderSize(item.manga) ?: return@forEach
                        mutableState.update { state ->
                            state.copy(
                                items = state.items
                                    .map { if (it.manga.id == item.manga.id) it.copy(sizeBytes = size) else it }
                                    .toImmutableList(),
                            )
                        }
                    }
                }
        }
    }

    init {
        // How many of each title's downloaded chapters are upscaled, again whenever a chapter is upscaled
        screenModelScope.launchIO {
            combine(
                state.map { current -> current.items.map { it.manga } }.distinctUntilChanged(),
                GarasuChapterUpscaler.upscaledChapters,
                GarasuChapterUpscaler.olderUpscales,
                downloadCache.changes,
            ) { mangas, upscaled, older, _ -> mangas to (upscaled - older) }
                .collectLatest { (mangas, upscaled) ->
                    val counts = mangas.associate { it.id to upscaledCount(it, upscaled) }
                    mutableState.update { state ->
                        state.copy(
                            items = state.items
                                .map { it.copy(upscaledCount = counts[it.manga.id] ?: it.upscaledCount) }
                                .toImmutableList(),
                        )
                    }
                }
        }
    }

    private suspend fun upscaledCount(manga: Manga, upscaled: Set<Long>): Int {
        if (upscaled.isEmpty()) return 0
        return getChaptersByMangaId.await(manga.id).count { chapter ->
            chapter.id in upscaled && isDownloaded(manga, chapter)
        }
    }

    private fun isDownloaded(manga: Manga, chapter: Chapter) = downloadManager.isChapterDownloaded(
        chapter.name,
        chapter.scanlator,
        chapter.url,
        manga.ogTitle,
        manga.source,
    )

    private fun folderSize(manga: Manga): Long? {
        val source = sourceManager.get(manga.source) ?: return null
        val dir = downloadProvider.findMangaDir(manga.ogTitle, source) ?: return null
        return try {
            dir.listFiles()?.sumOf { file ->
                if (file.isDirectory) {
                    file.listFiles()?.sumOf { it.length() } ?: 0L
                } else {
                    file.length()
                }
            } ?: 0L
        } catch (_: Exception) {
            null
        }
    }

    fun requestDelete(manga: Manga?) {
        mutableState.update { it.copy(deleting = manga) }
    }

    fun delete(manga: Manga) {
        mutableState.update { it.copy(deleting = null) }
        val source = sourceManager.get(manga.source) ?: return
        downloadManager.deleteManga(manga, source)
    }

    @Immutable
    data class Item(
        val manga: Manga,
        val chapterCount: Int,
        val sizeBytes: Long?,
        /** Garasu: files in the entry's folder that aren't one of its chapters. */
        val otherCount: Int = 0,
        /** Garasu: that file's name, if there's one and no chapter. */
        val otherName: String? = null,
        /** Garasu: how many of the downloaded chapters are upscaled. */
        val upscaledCount: Int = 0,
    )

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val items: ImmutableList<Item> = persistentListOf(),
        val deleting: Manga? = null,
    ) {
        val totalChapters: Int get() = items.sumOf { it.chapterCount }
        val totalBytes: Long get() = items.sumOf { it.sizeBytes ?: 0L }
    }
}
// KMK <--
