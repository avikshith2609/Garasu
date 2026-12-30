package tachiyomi.domain.source.search

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GenreFiltersTest {

    private class Tri(name: String) : Filter.TriState(name)
    private class Check(name: String) : Filter.CheckBox(name)
    private class Choice(name: String, vararg values: String) : Filter.Select<String>(name, arrayOf(*values))
    private class TriGroup(name: String) : Filter.Group<Tri>(name, List(6) { Tri("$name $it") })
    private class CheckGroup(name: String) : Filter.Group<Check>(name, List(6) { Check("$name $it") })
    private class Modes(vararg modes: Choice) : Filter.Group<Choice>("Tags mode", modes.toList())

    private fun sections(vararg filters: Filter<*>) = GenreFilters.of(FilterList(*filters)).sections.map { it.name }

    @Test
    fun `finds genres and leaves other groups alone`() {
        sections(
            CheckGroup("Genres"),
            CheckGroup("Status"),
            CheckGroup("Content rating"),
            CheckGroup("Publication demographic"),
            CheckGroup("Original language"),
            CheckGroup("Géneros"),
            CheckGroup("Жанры"),
            CheckGroup("Exclude genres"),
            CheckGroup("Tags"),
            TriGroup("Format"),
            TriGroup("Theme"),
            TriGroup("Status"),
        ) shouldBe listOf("Genres", "Géneros", "Жанры", "Tags", "Format", "Theme")
    }

    @Test
    fun `finds a genre that's a single choice`() {
        val genres = arrayOf("Action", "Comedy", "Drama", "Horror", "Magic")
        sections(
            Choice("Genre", "All", *genres),
            Choice("Category", "<select>", *genres),
            Choice("Tag", "", *genres),
            // Always asks for one
            Choice("Genre", *genres),
            Choice("Genre", "Allegory", *genres),
            Choice("Genre mode", "All", *genres),
            Choice("Sort by", "All", *genres),
        ) shouldBe listOf("Genre", "Category", "Tag")
        GenreFilters.of(FilterList(Choice("Genre", "All", *genres))).sections.single().genres.map { it.name } shouldBe
            genres.toList()
    }

    @Test
    fun `finds the source's own choice between all and any`() {
        fun switches(vararg filters: Filter<*>) = GenreFilters.of(FilterList(TriGroup("Genres"), *filters))
        switches(Choice("Genre Inclusion Mode", "OR", "AND")).isSwitch(1) shouldBe true
        switches(Choice("Genre condition", "OR (having one of them)", "AND (having all)")).isSwitch(1) shouldBe true
        switches(Choice("Match mode", "All (AND)", "Any (OR)")).isSwitch(1) shouldBe true
        switches(Choice("Genre Exclusion Mode", "OR", "AND")).isSwitch(1) shouldBe false
        switches(Choice("Status", "All", "Ongoing")).isSwitch(1) shouldBe false
        val modes = switches(
            Modes(Choice("Included tags mode", "And", "Or"), Choice("Excluded tags mode", "And", "Or")),
        )
        modes.isSwitch(1, 0) shouldBe true
        modes.isSwitch(1, 1) shouldBe false
    }

    @Test
    fun `reads what the source's own filters have`() {
        val filters = FilterList(TriGroup("Genres"), Choice("Genre mode", "AND", "OR")).withGarasu()
        val genres = GenreFilters.of(filters)
        val (first, second, third) = genres.sections.single().genres
        (filters[0] as TriGroup).state[0].state = Filter.TriState.STATE_INCLUDE
        (filters[0] as TriGroup).state[2].state = Filter.TriState.STATE_EXCLUDE
        genres.picks(filters) shouldBe mapOf(first to GenrePick.ALL, third to GenrePick.NONE)
        (filters[1] as Choice).state = 1
        genres.picks(filters) shouldBe mapOf(first to GenrePick.ANY, third to GenrePick.NONE)

        genres.setPicks(filters, mapOf(first to GenrePick.ALL, second to GenrePick.ALL))
        (filters[1] as Choice).state shouldBe 0
        genres.picks(filters) shouldBe mapOf(first to GenrePick.ALL, second to GenrePick.ALL)
        genres.setPicks(filters, emptyMap())
        genres.picks(filters) shouldBe emptyMap<Genre, GenrePick>()
        filters.garasu!!.state shouldBe ""
    }

    @Test
    fun `a source without filters gets none`() {
        FilterList().withGarasu().size shouldBe 0
        FilterList(TriGroup("Genres")).withGarasu().withGarasu().size shouldBe 2
        FilterList(TriGroup("Genres")).withGarasu().withoutGarasu().size shouldBe 1
    }
}
