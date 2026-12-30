package tachiyomi.domain.source.search

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * A genre (or tag, or theme) that a source can filter by.
 *
 * @property key what it's saved as: the name of its filter and its own.
 */
data class Genre(
    val key: String,
    val name: String,
    internal val section: Int,
    internal val item: Int,
)

/**
 * One of the source's filters that holds genres.
 *
 * @property index its place in the source's list.
 */
class GenreSection internal constructor(
    val name: String,
    val genres: List<Genre>,
    val index: Int,
    internal val kind: Kind,
) {
    internal enum class Kind {
        /** Each genre can be asked for or left out. */
        TRI_STATE,

        /** Each genre can be asked for. */
        CHECK_BOX,

        /** Only one genre can be asked for at a time. */
        SELECT,
    }
}

/**
 * Finds the genres among a source's filters. It only keeps where they are, so it works on every list the source gives
 * that looks the same.
 */
class GenreFilters private constructor(
    val sections: List<GenreSection>,
    private val switch: Switch?,
) {
    /** The source's own choice between all and any of the genres. [item] is its place in a group, if it's in one. */
    private class Switch(val index: Int, val item: Int?, val all: Int, val any: Int)

    private val byKey: Map<String, Genre> = sections.flatMap { it.genres }.associateBy { it.key }

    internal val hasSwitch get() = switch != null

    internal fun section(genre: Genre): GenreSection = sections.first { it.index == genre.section }

    /** Whether the filter at [index] of the list holds genres. */
    fun isSection(index: Int): Boolean = sections.any { it.index == index }

    /** Whether this is the source's own choice between all and any, which [GenrePick] replaces. */
    fun isSwitch(index: Int, item: Int? = null): Boolean =
        switch != null && switch.index == index && switch.item == item

    /** The genres picked in [filters]: with Garasu's operators, or else the ones that the source's own filters have. */
    fun picks(filters: FilterList): Map<Genre, GenrePick> {
        val own = filters.garasu?.data?.picks.orEmpty()
        if (own.isNotEmpty()) {
            return own.mapNotNull { (key, pick) -> byKey[key]?.let { it to pick } }.toMap()
        }
        val include = if (switch != null && switch(filters)?.state == switch.any) GenrePick.ANY else GenrePick.ALL
        return buildMap {
            sections.forEach { section ->
                val filter = filters.list.getOrNull(section.index)
                section.genres.forEach { genre ->
                    val pick = when (val item = item(filter, genre)) {
                        is Filter.TriState -> when {
                            item.isIncluded() -> include
                            item.isExcluded() -> GenrePick.NONE
                            else -> null
                        }
                        is Filter.CheckBox -> include.takeIf { item.state }
                        is Filter.Select<*> -> GenrePick.ALL.takeIf { item.state == genre.item }
                        else -> null
                    }
                    if (pick != null) put(genre, pick)
                }
            }
        }
    }

    /** Keeps [picks] in [filters], in the source's own filters too as far as those can say it. */
    fun setPicks(filters: FilterList, picks: Map<Genre, GenrePick>) {
        filters.garasu?.let { own -> own.data = own.data.copy(picks = picks.mapKeys { it.key.key }) }
        val included = picks.filterValues { it != GenrePick.NONE }
        write(
            filters = filters,
            include = included.keys.groupBy { it.section }
                .flatMap { (_, genres) -> genres.takeIf { it.size == 1 || section(it[0]).kind != SELECT }.orEmpty() }
                .toSet(),
            exclude = picks.keys - included.keys,
            any = included.isNotEmpty() && included.values.all { it == GenrePick.ANY },
        )
    }

    /** Sets the source's own filters to exactly these genres. */
    internal fun write(filters: FilterList, include: Set<Genre>, exclude: Set<Genre>, any: Boolean) {
        sections.forEach { section ->
            val filter = filters.list.getOrNull(section.index)
            if (section.kind == SELECT) (filter as? Filter.Select<*>)?.state = 0
            section.genres.forEach { genre ->
                when (val item = item(filter, genre)) {
                    is Filter.TriState -> item.state = when (genre) {
                        in include -> Filter.TriState.STATE_INCLUDE
                        in exclude -> Filter.TriState.STATE_EXCLUDE
                        else -> Filter.TriState.STATE_IGNORE
                    }
                    is Filter.CheckBox -> item.state = genre in include
                    is Filter.Select<*> -> if (genre in include) item.state = genre.item
                    else -> Unit
                }
            }
        }
        if (include.isNotEmpty()) switch(filters)?.state = if (any) switch!!.any else switch!!.all
    }

    private fun item(filter: Filter<*>?, genre: Genre): Any? = when (filter) {
        is Filter.Group<*> -> filter.state.getOrNull(genre.item)
        else -> filter
    }

    private fun switch(filters: FilterList): Filter.Select<*>? {
        val filter = filters.list.getOrNull(switch?.index ?: return null)
        return (if (switch.item == null) filter else (filter as? Filter.Group<*>)?.state?.getOrNull(switch.item))
            as? Filter.Select<*>
    }

    companion object {
        private val SELECT = GenreSection.Kind.SELECT

        fun of(filters: FilterList): GenreFilters {
            val sections = filters.list.mapIndexedNotNull { index, filter ->
                when (filter) {
                    is Filter.Group<*> -> group(index, filter)
                    is Filter.Select<*> -> select(index, filter)
                    else -> null
                }
            }
            return GenreFilters(sections, if (sections.isEmpty()) null else findSwitch(filters))
        }

        private fun group(index: Int, filter: Filter.Group<*>): GenreSection? {
            if (filter.state.size < 2 || NOT_GENRES.containsMatchIn(filter.name)) return null
            val kind = when {
                filter.state.all { it is Filter.TriState } -> GenreSection.Kind.TRI_STATE
                !GENRES.containsMatchIn(filter.name) -> return null
                filter.state.all { it is Filter.CheckBox } -> GenreSection.Kind.CHECK_BOX
                else -> return null
            }
            return section(index, filter.name, kind, filter.state.map { (it as Filter<*>).name })
        }

        private fun select(index: Int, filter: Filter.Select<*>): GenreSection? {
            if (!GENRES.containsMatchIn(filter.name) || NOT_GENRES.containsMatchIn(filter.name)) return null
            val names = filter.values.map { it.toString() }
            // The first has to be the one that picks nothing
            if (names.size < 5 || !NOTHING.containsMatchIn(names[0])) return null
            return section(index, filter.name, SELECT, names, from = 1)
        }

        private fun section(
            index: Int,
            name: String,
            kind: GenreSection.Kind,
            names: List<String>,
            from: Int = 0,
        ): GenreSection {
            val genres = names.mapIndexed { item, genre -> Genre("$name/$genre", genre.trim(), index, item) }
                .drop(from)
                .filter { it.name.isNotEmpty() }
                .distinctBy { it.key }
            return GenreSection(name, genres, index, kind)
        }

        private fun findSwitch(filters: FilterList): Switch? {
            val selects = filters.list.flatMapIndexed { index, filter ->
                when (filter) {
                    is Filter.Select<*> -> listOf(Triple(index, null, filter))
                    is Filter.Group<*> -> filter.state.mapIndexedNotNull { item, inner ->
                        (inner as? Filter.Select<*>)?.let { Triple(index, item, it) }
                    }
                    else -> emptyList()
                }
            }
            return selects.firstNotNullOfOrNull { (index, item, select) ->
                val names = select.values.map { it.toString() }
                val all = names.indexOfFirst { ALL.containsMatchIn(it) }
                val any = names.indexOfFirst { ANY.containsMatchIn(it) }
                Switch(index, item, all, any).takeIf {
                    names.size == 2 && all >= 0 && any >= 0 && all != any && !NOT_SWITCH.containsMatchIn(select.name)
                }
            }
        }

        private fun words(vararg starts: String) =
            Regex(starts.joinToString("|", prefix = "(?<![\\p{L}])(", postfix = ")"), RegexOption.IGNORE_CASE)

        private val GENRES = words(
            "genre", "géner", "gêner", "gener[eoi]", "tags?(?!\\p{L})", "theme", "tema", "thème", "categor", "catégor",
            "kategor", "tür", "thể loại", "жанр", "тег", "темы", "категор", "ジャンル", "タグ", "장르", "태그",
            "类型", "類型", "题材", "題材", "标签", "標籤", "分类", "分類", "تصنيف", "التصنيف",
        )
        private val NOT_GENRES = words(
            "status", "stat[eou](?!\\p{L})", "estado", "état", "types?(?!\\p{L})", "tipo", "rating", "demogra",
            "lang", "idioma", "year", "mode", "order", "sort", "exclu", "without", "page", "favou?r", "my ", "lists?",
            "статус", "тип(?!\\p{L})", "возраст", "формат выпуска", "демограф", "мои ", "язык",
        )
        private val NOTHING = Regex(
            "^[^\\p{L}]*$|^[^\\p{L}]*((all|any|none|no|not|select|choose|default|everything|tod[oa]s?|tous|tout|" +
                "tutt[ie]|alle|cualquiera|qualquer|semua|tất cả|все|любо[йе]|hepsi|tümü)(?!\\p{L})|" +
                "全部|すべて|전체|الكل)",
            RegexOption.IGNORE_CASE,
        )
        private val ALL = Regex(
            "^[^\\p{L}]*(and|all|every|match all|y|e|et|und|и)(?!\\p{L})",
            RegexOption.IGNORE_CASE,
        )
        private val ANY = Regex(
            "^[^\\p{L}]*(or|any|at least|match any|o|ou|oder|или)(?!\\p{L})",
            RegexOption.IGNORE_CASE,
        )
        private val NOT_SWITCH =
            words("exclu", "keyword", "title", "author", "artist", "status", "type", "sort", "order")
    }
}
