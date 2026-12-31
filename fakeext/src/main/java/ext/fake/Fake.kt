package ext.fake

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.delay
import okhttp3.Response
import kotlin.random.Random

class FakeFactory : SourceFactory {
    override fun createSources(): List<Source> =
        listOf("Thunder Test", "All Test", "Dex Test", "One Test", "Check Test", "Plain Test").map { Site(it) }
}

private val common = mapOf(
    "Action" to 45, "Adventure" to 35, "Comedy" to 30, "Fantasy" to 45, "Harem" to 18, "Isekai" to 28, "Magic" to 25,
    "Martial Arts" to 22, "Romance" to 25, "System" to 22,
)
private val rare = ("Adult,Apocalypse,Bloody,Cooking,Crime,Cultivation,Demon,Dragon,Drama,Dungeon,Ecchi,Game,Genius,Ghosts," +
    "Hero,Historical,Horror,Hunter,Josei,Kids,Loop,Mafia,Manhwa,Mature,Mecha,Medical,Military,Monster,Murim,Music," +
    "Mystery,Necromancer,Office Workers,Overpowered,Post-Apocalyptic,Psychological,Regression,Reincarnation,Return," +
    "Revenge,School Life,Sci-Fi,Seinen,Shoujo,Shounen,Slice of Life,Sports,Super Power,Supernatural,Survival," +
    "Suspense,Thriller,Time Travel,Tower,Tragedy,Video Game,Villain,Violence,Virtual Reality,Wuxia").split(',')
private val names = (common.keys + rare).sorted()
private val titles = Random(5).let { r ->
    List(900) { n -> n to names.filter { r.nextInt(100) < (common[it] ?: 3) } }
}

class Site(override val name: String) : HttpSource() {
    override val lang = "en"
    override val supportsLatest = true
    override val baseUrl = "http://10.0.2.2:8000"
    override fun pageListParse(response: Response): List<Page> = List(6) { Page(it, "", "$baseUrl/p${it + 1}.png") }

    class Tri(name: String) : Filter.TriState(name)
    class Check(name: String) : Filter.CheckBox(name)
    class TriGroup(name: String, items: List<String>) : Filter.Group<Tri>(name, items.map { Tri(it) })
    class CheckGroup(name: String, items: List<String>) : Filter.Group<Check>(name, items.map { Check(it) })
    class Choice(name: String, vararg options: String) : Filter.Select<String>(name, arrayOf(*options))
    class Modes : Filter.Group<Choice>(
        "Tags mode",
        listOf(Choice("Included tags mode", "And", "Or"), Choice("Excluded tags mode", "And", "Or").also { it.state = 1 }),
    )
    class Input(name: String) : Filter.Text(name)
    class Order : Filter.Sort("Sort", arrayOf("Popularity", "Latest update", "Alphabetical", "Rating"), Selection(0, false))

    override fun getFilterList(): FilterList = when (name) {
        "Thunder Test" -> FilterList(
            Filter.Separator(), Input("Author"), Input("Year"),
            Choice("Status", "All", "Ongoing", "Completed", "Hiatus", "Dropped"),
            Choice("Type", "All", "Manga", "Manhwa", "Manhua", "Comic"),
            Choice("Sort By", "Default", "A-Z", "Z-A", "Latest Update", "Latest Added", "Popular"),
            Filter.Header("Genre exclusion is not available for all sources"), TriGroup("Genre", names),
        )
        "All Test" -> FilterList(Input("Author"), Order(), TriGroup("Genres", names))
        "Dex Test" -> FilterList(
            CheckGroup("Content rating", listOf("Safe", "Suggestive", "Erotica")),
            CheckGroup("Publication demographic", listOf("None", "Shounen", "Shoujo", "Seinen", "Josei")),
            CheckGroup("Status", listOf("Ongoing", "Completed", "Hiatus", "Abandoned")), Order(), Modes(),
            TriGroup("Genre", names.take(35)), TriGroup("Theme", names.drop(35)),
        )
        "One Test" -> FilterList(Filter.Header("NOTE: Ignored if using text search!"), Choice("Genre", "All", *names.toTypedArray()))
        "Check Test" -> FilterList(Choice("Status", "All", "Ongoing", "Completed"), CheckGroup("Genres", names))
        else -> FilterList(Input("Author"), Order())
    }

    private suspend fun page(found: List<Pair<Int, List<String>>>, page: Int): MangasPage {
        delay(150)
        return MangasPage(
            found.drop((page - 1) * 24).take(24).map { (n, genres) ->
                SManga.create().apply {
                    url = "/t$n"
                    title = "$n ${genres.joinToString("/")}"
                    thumbnail_url = "$baseUrl/c${n % 24}.png"
                }
            },
            found.size > page * 24,
        )
    }

    override suspend fun getPopularManga(page: Int): MangasPage {
        android.util.Log.i("SITE", "$name popular page $page")
        return page(titles, page)
    }
    override suspend fun getLatestUpdates(page: Int) = page(titles.reversed(), page)
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val include = mutableListOf<String>()
        val exclude = mutableListOf<String>()
        var any = name == "Thunder Test" || name == "Check Test"
        filters.forEach { filter ->
            when (filter) {
                is TriGroup -> {
                    include += filter.state.filter { it.isIncluded() }.map { it.name }
                    if (name != "Thunder Test") exclude += filter.state.filter { it.isExcluded() }.map { it.name }
                }
                is CheckGroup -> if (filter.name == "Genres") include += filter.state.filter { it.state }.map { it.name }
                is Choice -> if (filter.name == "Genre" && filter.state > 0) include += names[filter.state - 1]
                is Modes -> any = filter.state[0].state == 1
                else -> {}
            }
        }
        android.util.Log.i("SITE", "$name page $page: +$include -$exclude any=$any")
        return page(
            titles.filter { (_, genres) ->
                (include.isEmpty() || if (any) include.any { it in genres } else genres.containsAll(include)) &&
                    exclude.none { it in genres }
            },
            page,
        )
    }
}
