package tachiyomi.domain.source.search

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RaisedSearchMetadata
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * A search of a source with [GarasuFilters]: genres that a title must have, genres of which one is enough, and genres
 * that it must not have, on every source.
 *
 * What a source does with several genres at once is up to the site: some find the titles that have all of them, others
 * the ones that have any, and many can't leave a genre out. So the source is asked for all of them at once only where
 * that's known to give the titles with all of them ([finds] finds it out once per source). Otherwise it's asked
 * for one genre at a time, and the lists are combined here, page by page.
 *
 * Pages have to be asked for in order. A page that failed can be asked for again.
 */
class SourceSearch(
    private val sourceId: Long,
    filters: FilterList,
    private val newFilters: () -> FilterList,
    private val notes: Notes = Notes.shared,
    private val search: suspend (page: Int, filters: FilterList) -> MangasPage,
) {
    constructor(source: Source, query: String, filters: FilterList) : this(
        sourceId = source.id,
        filters = filters,
        newFilters = source::getFilterList,
        search = { page, sourceFilters -> source.getSearchManga(page, query, sourceFilters) },
    )

    private val own = filters.garasu?.data ?: GarasuFilters.Data()
    private val given = filters.withoutGarasu()
    private val genres = GenreFilters.of(given)

    // Without operators of Garasu's, the source's own filters are used as they are
    private val picks = if (own.picks.isEmpty()) emptyMap() else genres.picks(filters)

    /** One of these is enough. With only one, it's as good as required. */
    private val any = picks.filterValues { it == GenrePick.ANY }.keys.takeIf { it.size > 1 }.orEmpty()
    private val required = picks.filterValues { it != GenrePick.NONE }.keys - any
    private val none = picks.filterValues { it == GenrePick.NONE }.keys

    private val isPlain = any.isEmpty() && required.size < 2 && none.isEmpty() && own.words.isEmpty()

    /** The filters other than the genres, as they are now, or null if the source's filters can't be copied. */
    private val base: FilterList? = if (isPlain) null else copy()

    private val requests = Semaphore(MAX_REQUESTS)
    private val oneAtATime = Mutex()
    private val queries = ConcurrentHashMap<Triple<Set<Genre>, Set<Genre>, Boolean>, Query>()
    private val building = Mutex()
    private var result: Pages? = null

    suspend fun page(number: Int): MangasPage {
        if (isPlain) return search(number, given)
        val pages = building.withLock { result ?: build().also { result = it } }
        val chunk = pages.get(number) ?: return MangasPage(emptyList(), false)
        val mangas = chunk.entries.map { it.manga }
        val metadata = chunk.entries.mapNotNull { it.metadata }
        return if (metadata.isNotEmpty() && metadata.size == mangas.size) {
            MetadataMangasPage(mangas, chunk.hasNext, metadata)
        } else {
            MangasPage(mangas, chunk.hasNext)
        }
    }

    private suspend fun build(): Pages {
        val canExclude = none.filterTo(hashSetOf()) { genres.section(it).kind == GenreSection.Kind.TRI_STATE }
        val excluded = if (canExclude.isNotEmpty() && excludes(canExclude)) canExclude else emptySet()
        val found = combine(Out(excluded, none - excluded))
        return if (none.isEmpty() && own.words.isEmpty()) found else Fitting(found)
    }

    /** The genres to leave out: those that the source does, and those that are left to do here. */
    private class Out(val bySource: Set<Genre>, val byUs: Set<Genre>)

    /** The titles with all of [required] and one of [any]. */
    private suspend fun combine(out: Out): Pages {
        if (any.isEmpty()) return allOf(required, out)
        if (required.isEmpty()) return anyOf(any, out)
        return if (any.all { bundles(required + it, out).size == 1 }) {
            Union(any.map { atOnce(required + it, out) })
        } else {
            Both(listOf(allOf(required, out), anyOf(any, out)))
        }
    }

    private suspend fun allOf(picked: Set<Genre>, out: Out): Pages {
        val lists = bundles(picked, out).map { atOnce(it, out) }
        return lists.singleOrNull() ?: Both(lists)
    }

    private suspend fun anyOf(picked: Set<Genre>, out: Out): Pages {
        val lists = picked.groupBy { it.section }.values.flatMap { inSection ->
            // Worth finding out only if there's something to leave out, which takes the same requests
            val isAny = inSection.size > 1 && findsAny(inSection, ask = out.byUs.isNotEmpty(), out)
            if (isAny && out.byUs.all { findsAny(listOf(inSection[0], it), ask = true, out) }) {
                listOf(anyAtOnce(inSection.toSet(), out))
            } else {
                inSection.map { atOnce(setOf(it), out) }
            }
        }
        return lists.singleOrNull() ?: Union(lists)
    }

    /**
     * The titles with all of these genres, which the source can find at once.
     *
     * To leave one out here, the titles that have it are looked up. Those can't come later in their list than in the
     * one that they're taken out of, as long as all of them are in both. So that one page of each is enough, their
     * list is narrowed down as well, or else the other one is widened.
     */
    private suspend fun atOnce(picked: Set<Genre>, out: Out): Pages {
        val list = query(picked, out.bySource)
        if (out.byUs.isEmpty()) return list
        if (out.byUs.all { bundles(picked + it, out).size == 1 }) {
            return Without(list, out.byUs.map { query(picked + it, out.bySource) })
        }
        if (picked.size == 1 && out.byUs.all { findsAny(picked + it, ask = true, out) }) return anyAtOnce(picked, out)
        return Without(list, out.byUs.map { query(setOf(it), out.bySource) }, isSure = false)
    }

    /** The titles with any of these genres, on a source that can find those. */
    private fun anyAtOnce(picked: Set<Genre>, out: Out): Pages {
        val list = query(picked + out.byUs, out.bySource, any = true)
        return if (out.byUs.isEmpty()) list else Without(list, out.byUs.map { query(setOf(it), out.bySource) })
    }

    /** Splits genres into as few searches as the source needs to find the titles with all of them. */
    private suspend fun bundles(picked: Set<Genre>, out: Out): List<Set<Genre>> {
        val bundles = mutableListOf<MutableSet<Genre>>()
        for (genre in picked) {
            var home: MutableSet<Genre>? = null
            for (bundle in bundles) {
                if (bundle.all { findsAll(it, genre, out) }) {
                    home = bundle
                    break
                }
            }
            if (home != null) home += genre else bundles += mutableSetOf(genre)
        }
        return bundles.ifEmpty { listOf(emptySet()) }
    }

    /** Whether the source, asked for both genres at once, finds the titles that have both. */
    private suspend fun findsAll(one: Genre, other: Genre, out: Out): Boolean =
        hasSwitchFor(listOf(one, other)) || finds(one, other, out) == Finds.ALL

    /** Whether the source, asked for these genres at once, finds the titles that have any. */
    private suspend fun findsAny(picked: Collection<Genre>, ask: Boolean, out: Out): Boolean {
        if (hasSwitchFor(picked)) return true
        val first = picked.first()
        return picked.drop(1).all { (if (ask) finds(first, it, out) else notes.finds[key(first, it)]) == Finds.ANY }
    }

    private fun hasSwitchFor(picked: Collection<Genre>) =
        genres.hasSwitch && picked.none { genres.section(it).kind == GenreSection.Kind.SELECT }

    private fun key(one: Genre, other: Genre) =
        Triple(sourceId, minOf(one.section, other.section), maxOf(one.section, other.section))

    /** What the source finds when it's asked for both genres at once. Null if that isn't clear. */
    private suspend fun finds(one: Genre, other: Genre, out: Out): Finds? {
        if (one.section == other.section && genres.section(one).kind == GenreSection.Kind.SELECT) return Finds.OTHER
        notes.finds[key(one, other)]?.let { return it }
        val (first, second, both) = coroutineScope {
            listOf(setOf(one), setOf(other), setOf(one, other))
                .map { async { query(it, out.bySource).get(1) ?: Chunk.NOTHING } }
                .awaitAll()
        }
        return compare(first, second, both)?.also { notes.finds[key(one, other)] = it }
    }

    /**
     * Whether the source leaves out the genres that it's told to. Those that don't are common, and give the same
     * titles whatever is left out.
     */
    private suspend fun excludes(excluded: Set<Genre>): Boolean {
        notes.excludes[sourceId]?.let { return it }
        val many = excluded + genres.sections.filter { it.kind == GenreSection.Kind.TRI_STATE }
            .flatMap { it.genres }
            .take(MANY_GENRES)
        val (everything, less) = coroutineScope {
            listOf(emptySet(), many).map { async { query(emptySet(), it).get(1) ?: Chunk.NOTHING } }.awaitAll()
        }
        // Few titles may all be without those genres. Leaving them out here is right in any case
        return (everything.urls != less.urls).also { if (it || everything.hasNext) notes.excludes[sourceId] = it }
    }

    private fun query(picked: Set<Genre>, excluded: Set<Genre>, any: Boolean = false): Query =
        queries.getOrPut(Triple(picked, excluded, any)) { Query(picked, excluded - picked, any) }

    /** A copy of the source's filters, so that searches can run side by side and later changes don't reach them. */
    private fun copy(): FilterList? = try {
        newFilters().takeIf { copyState(given.list, it.list) }
    } catch (_: Throwable) {
        // Throwable, not Exception: an extension can throw an Error (TODO(), a class missing from the app)
        null
    }

    private suspend fun request(page: Int, picked: Set<Genre>, excluded: Set<Genre>, any: Boolean): MangasPage {
        val filters = base?.let { base -> copy()?.takeIf { copyState(base.list, it.list) } }
        if (filters != null) {
            genres.write(filters, picked, excluded, any)
            return requests.withPermit { search(page, filters) }
        }
        return oneAtATime.withLock {
            val before = genres.picks(given)
            genres.write(given, picked, excluded, any)
            try {
                search(page, given)
            } finally {
                genres.setPicks(given, before)
            }
        }
    }

    private class Entry(val manga: SManga, val metadata: RaisedSearchMetadata?) {
        val url: String get() = manga.url
    }

    private class Chunk(val entries: List<Entry>, val hasNext: Boolean) {
        val urls by lazy { entries.mapTo(LinkedHashSet()) { it.url } }

        companion object {
            val NOTHING = Chunk(emptyList(), false)
        }
    }

    /** A list of titles that's loaded page by page. Pages are kept, so that several lists can be made from one. */
    private abstract class Pages {
        private val loaded = mutableListOf<Chunk>()
        private val loading = Mutex()

        /** The page, or null after the last one. */
        suspend fun get(number: Int): Chunk? = loading.withLock {
            while (loaded.size < number) {
                if (loaded.isNotEmpty() && !loaded.last().hasNext) return@withLock null
                loaded += load(loaded.size + 1)
            }
            loaded[number - 1]
        }

        /** Loads the page after the last one. What it keeps has to stay as it was if it fails. */
        protected abstract suspend fun load(number: Int): Chunk

        protected suspend fun List<Pages>.getAll(number: Int): List<Chunk?> = coroutineScope {
            map { async { it.get(number) } }.awaitAll()
        }
    }

    /** What the source finds for these genres. */
    private inner class Query(
        private val picked: Set<Genre>,
        private val excluded: Set<Genre>,
        private val any: Boolean,
    ) : Pages() {
        private val seen = hashSetOf<String>()
        private var nothingNew = 0

        override suspend fun load(number: Int): Chunk {
            val page = try {
                request(number, picked, excluded, any)
            } catch (e: HttpException) {
                // Many sites answer so when nothing is found
                if (e.code != 404 || (number == 1 && picked.size + excluded.size < 2)) throw e
                return Chunk.NOTHING
            }
            val metadata = (page as? MetadataMangasPage)?.mangasMetadata
            val entries = page.mangas.mapIndexed { index, manga -> Entry(manga, metadata?.getOrNull(index)) }
                .filter { seen.add(it.url) }
            // Some sites give their last page over and over
            nothingNew = if (entries.isEmpty()) nothingNew + 1 else 0
            return Chunk(entries, page.hasNextPage && nothingNew < 3)
        }
    }

    /** The titles that are in at least one of the lists, taking turns, which keeps the source's order about right. */
    private class Union(private val lists: List<Pages>) : Pages() {
        private val found = hashSetOf<String>()
        private var last = 0

        override suspend fun load(number: Int): Chunk {
            var at = last
            var entries: List<Entry>
            var hasNext: Boolean
            do {
                val chunks = lists.getAll(++at).filterNotNull()
                entries = (0..<(chunks.maxOfOrNull { it.entries.size } ?: 0))
                    .flatMap { index -> chunks.mapNotNull { it.entries.getOrNull(index) } }
                    .distinctBy { it.url }
                    .filter { it.url !in found }
                hasNext = chunks.any { it.hasNext }
            } while (entries.isEmpty() && hasNext)
            last = at
            entries.mapTo(found) { it.url }
            return Chunk(entries, hasNext)
        }
    }

    /** The titles that are in all of the lists, each as soon as it has turned up in the last of them. */
    private class Both(private val lists: List<Pages>) : Pages() {
        private val inLists = hashMapOf<String, MutableSet<Int>>()
        private val ended = hashSetOf<Int>()
        private val found = hashSetOf<String>()
        private var last = 0

        override suspend fun load(number: Int): Chunk {
            val entries = linkedMapOf<String, Entry>()
            var at = last
            var isOver = false
            do {
                lists.getAll(++at).forEachIndexed { list, chunk ->
                    chunk?.entries?.forEach { entry ->
                        val listsWithIt = inLists.getOrPut(entry.url) { hashSetOf() }
                        listsWithIt += list
                        if (listsWithIt.size == lists.size && entry.url !in found) entries.putIfAbsent(entry.url, entry)
                    }
                    if (chunk?.hasNext != true) ended += list
                }
                // Once a list has ended, only what's in it can still turn up
                isOver = ended.isNotEmpty() &&
                    inLists.values.none { it.size < lists.size && it.containsAll(ended) }
                val most = if (entries.isEmpty()) MANY_PAGES else FEW_PAGES
            } while (!isOver && entries.size < ENOUGH && at - last < most)
            last = at
            found += entries.keys
            return Chunk(entries.values.toList(), !isOver)
        }
    }

    /**
     * The titles of [list] without those in [leftOut].
     *
     * @param isSure whether a title comes no later in [leftOut] than in [list]. If not, it's looked for further on.
     */
    private class Without(
        private val list: Pages,
        private val leftOut: List<Pages>,
        private val isSure: Boolean = true,
    ) : Pages() {
        private var last = 0

        override suspend fun load(number: Int): Chunk {
            var at = last
            var entries: List<Entry>
            var hasNext: Boolean
            do {
                val urls = list.get(++at)?.urls.orEmpty()
                val following = if (isSure) emptySet() else list.get(at + 1)?.urls.orEmpty()
                val gone = coroutineScope {
                    leftOut.map { async { if (isSure) it.first(at) else it.upTo(urls.toList(), following, at) } }
                        .awaitAll()
                }
                entries = list.get(at)?.entries.orEmpty().filterNot { entry -> gone.any { entry.url in it } }
                hasNext = list.get(at)?.hasNext == true
            } while (entries.isEmpty() && hasNext && at - last < MANY_PAGES)
            last = at
            return Chunk(entries, hasNext)
        }

        private suspend fun Pages.first(pages: Int): Set<String> {
            val urls = hashSetOf<String>()
            for (number in 1..pages) urls += (get(number) ?: break).urls
            return urls
        }

        /**
         * This list for as far as it takes to tell which of [urls] are in it. Both lists have the source's order, so
         * once a title turns up here that comes after another one there, that one isn't in here anymore.
         */
        private suspend fun Pages.upTo(urls: List<String>, following: Set<String>, at: Int): Set<String> {
            val here = hashSetOf<String>()
            for (number in 1..3 * at + FAR) {
                here += (get(number) ?: break).urls
                if (urls.isEmpty() || urls.last() in here || following.any { it in here }) break
            }
            return here
        }
    }

    /** The titles of [list] that don't have one of [GarasuFilters.Data.words] in their title. */
    private inner class Fitting(private val list: Pages) : Pages() {
        private val names = none.map { it.name.lowercase() }
        private var last = 0

        override suspend fun load(number: Int): Chunk {
            var at = last
            var entries: List<Entry>
            var hasNext: Boolean
            do {
                val chunk = list.get(++at)
                entries = chunk?.entries.orEmpty().filter { fits(it.manga) }
                hasNext = chunk?.hasNext == true
            } while (entries.isEmpty() && hasNext && at - last < MANY_PAGES)
            last = at
            return Chunk(entries, hasNext)
        }

        private fun fits(manga: SManga): Boolean {
            if (own.words.any { manga.title.contains(it, ignoreCase = true) }) return false
            // A few sources say what a title's genres are right in the list
            return names.isEmpty() || manga.genre.orEmpty().split(',').none { it.trim().lowercase() in names }
        }
    }

    /** What a source finds when it's asked for two genres at once. */
    internal enum class Finds { ALL, ANY, OTHER }

    /** What was found out about how sources treat genres, for as long as the app runs. */
    class Notes {
        /** By source and the places of the two genres' filters. */
        internal val finds = ConcurrentHashMap<Triple<Long, Int, Int>, Finds>()

        /** By source: whether it really leaves out the genres that it's told to. */
        internal val excludes = ConcurrentHashMap<Long, Boolean>()

        companion object {
            val shared = Notes()
        }
    }

    private companion object {
        const val MAX_REQUESTS = 4

        /** Enough titles for a page. */
        const val ENOUGH = 20

        /** How many pages of each list to look through for a page of titles, if some were found, and if none were. */
        const val FEW_PAGES = 6
        const val MANY_PAGES = 30

        /** How many pages further to look for a title that may be anywhere in a list. */
        const val FAR = 10

        /** How many genres to leave out to see whether a source does so. */
        const val MANY_GENRES = 10

        /**
         * What a source gave for two genres at once ([both], its first page), by the first pages of the genres on
         * their own. Null if they don't tell.
         */
        fun compare(one: Chunk, other: Chunk, both: Chunk): Finds? {
            val onlyOne = both.urls.any { it in one.urls && it !in other.urls }
            val onlyOther = both.urls.any { it in other.urls && it !in one.urls }
            val isInEither = both.urls.all { it in one.urls || it in other.urls }
            // A title that has both, but isn't there, or one that surely doesn't have one of them, but is
            val isNotAll = (!both.hasNext && one.urls.any { it in other.urls && it !in both.urls }) ||
                listOf(one, other).any { single -> !single.hasNext && both.urls.any { it !in single.urls } }
            return when {
                // The same as for one of them alone: all of those have the other too, or it was ignored
                one.urls == other.urls || both.urls == one.urls || both.urls == other.urls -> null
                isNotAll -> if (onlyOne && onlyOther && isInEither) Finds.ANY else Finds.OTHER
                // All that have either would be at least as many as those, and begin with the first of them
                !both.hasNext && (one.hasNext || other.hasNext || !both.urls.containsAll(one.urls + other.urls)) ->
                    Finds.ALL
                !isInEither -> Finds.ALL
                onlyOne && onlyOther -> Finds.ANY
                else -> null
            }
        }

        /** Copies the state of filters to others that look the same. False if they don't. */
        fun copyState(from: List<*>, to: List<*>): Boolean {
            if (from.size != to.size) return false
            return from.indices.all { index ->
                val old = from[index]
                val new = to[index]
                if (old !is Filter<*> || new !is Filter<*>) return@all old == new
                if (old is Filter.Header || old is Filter.Separator) return@all old.javaClass == new.javaClass
                // The same filter again would be changed for all searches at once
                if (old === new || old.javaClass != new.javaClass || old.name != new.name) return@all false
                when (old) {
                    is Filter.Group<*> -> copyState(old.state, (new as Filter.Group<*>).state)
                    is Filter.Select<*> -> (new as Filter.Select<*>).let { select ->
                        select.state = old.state
                        select.values.size == old.values.size
                    }
                    is Filter.Text -> true.also { (new as Filter.Text).state = old.state }
                    is Filter.CheckBox -> true.also { (new as Filter.CheckBox).state = old.state }
                    is Filter.TriState -> true.also { (new as Filter.TriState).state = old.state }
                    is Filter.Sort -> true.also { (new as Filter.Sort).state = old.state }
                    is Filter.AutoComplete -> true.also { (new as Filter.AutoComplete).state = old.state }
                    is Filter.Header, is Filter.Separator -> true
                }
            }
        }
    }
}
