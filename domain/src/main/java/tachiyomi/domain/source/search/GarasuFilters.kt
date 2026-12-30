package tachiyomi.domain.source.search

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.model.Manga
import xyz.nulldev.ts.api.http.serializer.FilterSerializer

/** What a title has to do with a genre to be found. */
enum class GenrePick {
    /** The title has it. */
    ALL,

    /** The title has at least one of the genres picked like this. */
    ANY,

    /** The title doesn't have it. */
    NONE,
}

/**
 * Garasu's own filters, at the end of a source's list. They're a text filter, so that they're saved with a search and
 * passed between screens like the source's, but the source never gets them: [SourceSearch] takes them out.
 */
class GarasuFilters : Filter.Text(FilterSerializer.GARASU_FILTERS) {

    private var read: Pair<String, Data> = "" to Data()

    var data: Data
        get() {
            val text = state
            if (read.first != text) read = text to parse(text)
            return read.second
        }
        set(value) {
            state = if (value == Data()) "" else json.encodeToString(value)
        }

    /** @property picks the picked genres, by [Genre.key]. */
    @Serializable
    data class Data(
        val picks: Map<String, GenrePick> = emptyMap(),
        val hideInLibrary: Boolean = false,
        val hideOpened: Boolean = false,
        val withoutWords: String = "",
    ) {
        /** The words of [withoutWords], which are split by commas. */
        val words: List<String>
            get() = withoutWords.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        /** Whether [manga] is one that these filters leave in the results. */
        suspend fun shows(manga: Manga, getHistory: GetHistory): Boolean =
            !(hideInLibrary && manga.favorite) && !(hideOpened && getHistory.await(manga.id).isNotEmpty())
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): Data = try {
            if (text.isBlank()) Data() else json.decodeFromString(text)
        } catch (_: IllegalArgumentException) {
            Data()
        }
    }
}

/** Garasu's own filters in this list, if it has them. */
val FilterList.garasu: GarasuFilters?
    get() = list.lastOrNull { it is GarasuFilters } as GarasuFilters?

/** This list as the source knows it. */
fun FilterList.withoutGarasu(): FilterList {
    return if (garasu == null) this else FilterList(list.filterNot { it is GarasuFilters })
}

/** This list with Garasu's own filters, unless the source has no filters at all. */
fun FilterList.withGarasu(): FilterList {
    return if (list.isEmpty() || garasu != null) this else FilterList(list + GarasuFilters())
}
