package eu.kanade.tachiyomi.ui.download

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
/**
 * Garasu's "On device" downloads: every library entry with downloaded chapters, how many, and how
 * much room they take.
 */
class DownloadedMangaScreenModel(
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
) : StateScreenModel<DownloadedMangaScreenModel.State>(State()) {

    init {
        screenModelScope.launchIO {
            combine(getLibraryManga.subscribe(), downloadCache.changes) { library, _ -> library }
                .collectLatest { library ->
                    val items = library
                        .asSequence()
                        .map { it.manga }
                        .distinctBy { it.id }
                        .mapNotNull { manga ->
                            val count = downloadManager.getDownloadCount(manga)
                            if (count > 0) Item(manga = manga, chapterCount = count, sizeBytes = null) else null
                        }
                        .sortedBy { it.manga.title.lowercase() }
                        .toList()
                    mutableState.update { state ->
                        // Keep sizes already known while they're worked out again
                        val knownSizes = state.items.associate { it.manga.id to it.sizeBytes }
                        state.copy(
                            isLoading = false,
                            items = items.map { it.copy(sizeBytes = knownSizes[it.manga.id]) }.toImmutableList(),
                        )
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
