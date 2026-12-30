package tachiyomi.domain.source.search

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import xyz.nulldev.ts.api.http.serializer.FilterSerializer
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Made-up sites that each treat several genres differently, searched for the same things. */
class SourceSearchTest {

    private val names = listOf("Action", "Comedy", "Fantasy", "Harem", "Isekai", "Magic", "System", "Romance")

    /** 500 titles in the site's order, each with some of the genres. */
    private val titles: List<Pair<String, Set<String>>> = Random(7).let { random ->
        List(500) { number -> "Title $number" to names.filterTo(hashSetOf()) { random.nextInt(100) < 32 } }
    }

    private class Tri(name: String) : Filter.TriState(name)
    private class Check(name: String) : Filter.CheckBox(name)
    private class TriGenres(names: List<String>) : Filter.Group<Tri>("Genre", names.map { Tri(it) })
    private class CheckGenres(names: List<String>) : Filter.Group<Check>("Genres", names.map { Check(it) })
    private class OneGenre(names: List<String>) :
        Filter.Select<String>("Genre", (listOf("All") + names).toTypedArray())
    private class Mode : Filter.Select<String>("Genre mode", arrayOf("OR", "AND"))
    private class Status : Filter.Select<String>("Status", arrayOf("All", "Ongoing", "Completed"))
    private class Author : Filter.Text("Author")

    enum class Site(val filter: String, val finds: String, val excludes: Boolean = true) {
        ALL_OF("tri", "all"),
        ANY_OF("tri", "any"),
        LAST_ONE_ONLY("tri", "last"),
        CANNOT_EXCLUDE("tri", "all", excludes = false),
        ANY_OF_AND_CANNOT_EXCLUDE("tri", "any", excludes = false),
        CHECK_BOXES_ALL("check", "all"),
        CHECK_BOXES_ANY("check", "any"),
        HAS_A_SWITCH("switch", "switch"),
        ONE_AT_A_TIME("select", "all"),
    }

    private inner class Fake(val site: Site, val pageSize: Int = 20, val sameFilters: Boolean = false) {
        val requests = AtomicInteger()
        var failAt = -1
        private val filters = build()

        private fun build() = FilterList(
            listOfNotNull(
                Author(),
                Status(),
                Mode().takeIf { site.filter == "switch" },
                when (site.filter) {
                    "check" -> CheckGenres(names)
                    "select" -> OneGenre(names)
                    else -> TriGenres(names)
                },
            ),
        )

        fun newFilters() = if (sameFilters) filters else build()

        fun search(page: Int, filters: FilterList): MangasPage {
            check(filters.none { it is GarasuFilters })
            if (requests.getAndIncrement() == failAt) throw IOException("offline")
            var include = emptyList<String>()
            var exclude = emptyList<String>()
            var any = site.finds == "any"
            filters.forEach { filter ->
                when (filter) {
                    is TriGenres -> {
                        include = filter.state.filter { it.isIncluded() }.map { it.name }
                        exclude = filter.state.filter { it.isExcluded() }.map { it.name }
                    }
                    is CheckGenres -> include = filter.state.filter { it.state }.map { it.name }
                    is OneGenre -> include = listOfNotNull(names.getOrNull(filter.state - 1))
                    is Mode -> any = filter.state == 0
                    is Author -> filter.state shouldBe "Someone"
                    else -> {}
                }
            }
            if (site.finds == "last") include = include.takeLast(1)
            val found = titles.filter { (_, genres) ->
                (include.isEmpty() || if (any) include.any { it in genres } else genres.containsAll(include)) &&
                    (!site.excludes || exclude.none { it in genres })
            }
            val here = found.drop((page - 1) * pageSize).take(pageSize)
            return MangasPage(
                here.map { (title, _) ->
                    SManga.create().also {
                        it.url = "/$title"
                        it.title = title
                    }
                },
                hasNextPage = found.size > page * pageSize,
            )
        }

        fun searchFor(
            all: List<String> = emptyList(),
            any: List<String> = emptyList(),
            none: List<String> = emptyList(),
            words: String = "",
            notes: SourceSearch.Notes = SourceSearch.Notes(),
        ): SourceSearch {
            val filters = newFilters().withGarasu()
            filters.filterIsInstance<Author>().single().state = "Someone"
            val genres = GenreFilters.of(filters)
            val byName = genres.sections.single().genres.associateBy { it.name }
            val picks = all.map { byName.getValue(it) to GenrePick.ALL } +
                any.map { byName.getValue(it) to GenrePick.ANY } +
                none.map { byName.getValue(it) to GenrePick.NONE }
            genres.setPicks(filters, picks.toMap())
            filters.garasu!!.let { it.data = it.data.copy(withoutWords = words) }
            return SourceSearch(1L, filters, ::newFilters, notes) { page, list -> search(page, list) }
        }
    }

    private suspend fun SourceSearch.everything(): List<String> {
        val found = mutableListOf<String>()
        var number = 1
        do {
            val page = page(number++)
            found += page.mangas.map { it.title }
        } while (page.hasNextPage)
        return found
    }

    private fun right(
        all: List<String> = emptyList(),
        any: List<String> = emptyList(),
        none: List<String> = emptyList(),
    ) = titles.filter { (_, genres) ->
        genres.containsAll(all) && (any.isEmpty() || any.any { it in genres }) && none.none { it in genres }
    }.map { it.first }

    private fun check(
        site: Site,
        all: List<String> = emptyList(),
        any: List<String> = emptyList(),
        none: List<String> = emptyList(),
        sameFilters: Boolean = false,
    ) = runTest {
        val expected = right(all, any, none)
        expected.shouldNotBeEmpty()
        val found = Fake(site, sameFilters = sameFilters).searchFor(all, any, none).everything()
        found shouldContainExactlyInAnyOrder expected
    }

    @ParameterizedTest
    @EnumSource
    fun `one genre`(site: Site) = check(site, all = listOf("Action"))

    @ParameterizedTest
    @EnumSource
    fun `all of two`(site: Site) = check(site, all = listOf("Action", "Isekai"))

    @ParameterizedTest
    @EnumSource
    fun `all of three`(site: Site) = check(site, all = listOf("Action", "Isekai", "Magic"))

    @ParameterizedTest
    @EnumSource
    fun `any of three`(site: Site) = check(site, any = listOf("Harem", "Magic", "System"))

    @ParameterizedTest
    @EnumSource
    fun `all of some and any of others`(site: Site) =
        check(site, all = listOf("Action", "Fantasy"), any = listOf("Magic", "System"))

    @ParameterizedTest
    @EnumSource
    fun `one and any of others`(site: Site) = check(site, all = listOf("Romance"), any = listOf("Magic", "Comedy"))

    @ParameterizedTest
    @EnumSource
    fun `none of two`(site: Site) = check(site, none = listOf("Harem", "Romance"))

    @ParameterizedTest
    @EnumSource
    fun `one without another`(site: Site) = check(site, all = listOf("Action"), none = listOf("Harem"))

    @ParameterizedTest
    @EnumSource
    fun `everything at once`(site: Site) = check(
        site,
        all = listOf("Action", "Fantasy"),
        any = listOf("Magic", "System"),
        none = listOf("Harem"),
    )

    @ParameterizedTest
    @EnumSource
    fun `a source that gives the same filters every time`(site: Site) = check(
        site,
        all = listOf("Action", "Fantasy"),
        any = listOf("Magic", "System"),
        none = listOf("Harem"),
        sameFilters = true,
    )

    @Test
    fun `keeps the site's order for all of`() = runTest {
        val genres = listOf("Action", "Isekai")
        Site.entries.filter { it.filter != "select" && it.finds != "any" && it.finds != "last" }.forEach { site ->
            Fake(site).searchFor(all = genres).everything() shouldContainExactly right(all = genres)
        }
    }

    @Test
    fun `asks no more than needed once a source is known`() = runTest {
        val notes = SourceSearch.Notes()
        val fake = Fake(Site.ALL_OF)
        fake.searchFor(all = listOf("Action", "Isekai"), notes = notes).page(1)
        fake.requests.get() shouldBe 3
        fake.requests.set(0)
        fake.searchFor(all = listOf("Fantasy", "Magic", "Action"), notes = notes).page(1)
        fake.requests.get() shouldBe 1
        fake.requests.set(0)
        fake.searchFor(all = listOf("Action"), any = listOf("Magic", "Isekai"), notes = notes).page(1)
        fake.requests.get() shouldBe 2
    }

    @Test
    fun `finds the first page without going through whole lists`() = runTest {
        val fake = Fake(Site.ANY_OF)
        fake.searchFor(all = listOf("Action", "Isekai")).page(1).mangas.shouldNotBeEmpty()
        fake.requests.get() shouldBeLessThanOrEqual 13
    }

    @ParameterizedTest
    @EnumSource
    fun `a page that failed can be tried again`(site: Site) = runTest {
        val all = listOf("Action", "Fantasy")
        val any = listOf("Magic", "System")
        val none = listOf("Harem")
        for (failAt in 0..12) {
            val fake = Fake(site)
            fake.failAt = failAt
            val search = fake.searchFor(all, any, none)
            val found = mutableListOf<String>()
            var number = 1
            while (true) {
                val page = try {
                    search.page(number)
                } catch (_: IOException) {
                    search.page(number)
                }
                found += page.mangas.map { it.title }
                if (!page.hasNextPage) break
                number++
            }
            found shouldContainExactlyInAnyOrder right(all, any, none)
        }
    }

    @Test
    fun `a failure is shown`() = runTest {
        val fake = Fake(Site.ANY_OF)
        fake.failAt = 1
        shouldThrow<IOException> { fake.searchFor(all = listOf("Action", "Magic")).page(1) }
    }

    @Test
    fun `leaves out words`() = runTest {
        val found = Fake(Site.ALL_OF).searchFor(all = listOf("Action"), words = "title 1, 7").everything()
        found shouldContainExactly right(all = listOf("Action")).filterNot { it.startsWith("Title 1") || '7' in it }
    }

    @Test
    fun `nothing found ends`() = runTest {
        Site.entries.forEach { site ->
            Fake(site).searchFor(all = names).everything() shouldContainExactlyInAnyOrder right(all = names)
            Fake(site).searchFor(all = listOf("Action"), words = "title").everything().shouldBeEmpty()
        }
    }

    @Test
    fun `later changes don't reach a search`() = runTest {
        val fake = Fake(Site.ALL_OF)
        val filters = fake.newFilters().withGarasu()
        filters.filterIsInstance<Author>().single().state = "Someone"
        val genres = GenreFilters.of(filters)
        val (action, comedy) = genres.sections.single().genres
        genres.setPicks(filters, mapOf(action to GenrePick.ALL, comedy to GenrePick.ALL))
        val search = SourceSearch(1L, filters, fake::newFilters, SourceSearch.Notes()) { page, list ->
            fake.search(page, list)
        }
        genres.setPicks(filters, emptyMap())
        filters.filterIsInstance<Author>().single().state = "Someone else"
        search.everything() shouldContainExactly right(all = listOf("Action", "Comedy"))
    }

    @Test
    fun `saved searches keep the operators`() {
        val fake = Fake(Site.ANY_OF)
        val filters = fake.newFilters().withGarasu()
        val genres = GenreFilters.of(filters)
        val (action, comedy, fantasy, harem) = genres.sections.single().genres
        val picks = mapOf(
            action to GenrePick.ALL,
            comedy to GenrePick.ANY,
            fantasy to GenrePick.ANY,
            harem to GenrePick.NONE,
        )
        genres.setPicks(filters, picks)
        filters.garasu!!.let { it.data = it.data.copy(hideOpened = true, withoutWords = "raw") }
        val json = FilterSerializer().serialize(filters)

        val restored = fake.newFilters().withGarasu()
        FilterSerializer().deserialize(restored, json)
        GenreFilters.of(restored).picks(restored) shouldBe picks
        restored.garasu!!.data shouldBe filters.garasu!!.data
        restored.filterIsInstance<TriGenres>().single().state.map { it.state } shouldBe listOf(1, 1, 1, 2, 0, 0, 0, 0)

        // Another app knows only the source's filters
        val plain = fake.newFilters()
        FilterSerializer().deserialize(plain, json)
        plain.filterIsInstance<TriGenres>().single().state.map { it.state } shouldBe listOf(1, 1, 1, 2, 0, 0, 0, 0)

        // The source has one more filter by now
        val changed = FilterList(fake.newFilters().list + Status()).withGarasu()
        FilterSerializer().deserialize(changed, json)
        changed.garasu!!.data shouldBe filters.garasu!!.data
    }

    @Test
    fun `a search saved before runs as the source does it`() = runTest {
        val fake = Fake(Site.ANY_OF)
        val filters = fake.newFilters().withGarasu()
        filters.filterIsInstance<Author>().single().state = "Someone"
        filters.filterIsInstance<TriGenres>().single().state.take(2)
            .forEach { it.state = Filter.TriState.STATE_INCLUDE }
        val search = SourceSearch(1L, filters, fake::newFilters, SourceSearch.Notes()) { page, list ->
            fake.search(page, list)
        }
        search.everything() shouldContainExactly right(any = listOf("Action", "Comedy"))
    }
}
