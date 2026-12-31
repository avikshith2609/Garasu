package eu.kanade.presentation.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.AutoCompleteItem
import eu.kanade.tachiyomi.ui.browse.source.browse.MangaDexFilterHeader
import eu.kanade.tachiyomi.ui.browse.source.browse.SavedSearchItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.domain.source.search.GarasuFilters
import tachiyomi.domain.source.search.Genre
import tachiyomi.domain.source.search.GenreFilters
import tachiyomi.domain.source.search.GenrePick
import tachiyomi.domain.source.search.GenreSection
import tachiyomi.domain.source.search.garasu
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.SelectItem
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.glass.GlassSegmentedControl
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The filters of a source. On a tablet, the genres are next to everything else, so that all of it is in sight; on a
 * phone they're below it.
 *
 * Genres are picked with an operator: all of them, any of them, or none of them. See [GenrePick].
 */
@Composable
fun GarasuFilterSheet(
    onDismissRequest: () -> Unit,
    filters: FilterList,
    onReset: () -> Unit,
    onFilter: () -> Unit,
    onUpdate: (FilterList) -> Unit,
    startExpanded: Boolean,
    savedSearches: ImmutableList<EXHSavedSearch>,
    onSave: (() -> Unit)?,
    onSavedSearch: (EXHSavedSearch) -> Unit,
    onSavedSearchPress: (EXHSavedSearch) -> Unit,
    onSavedSearchPressDesc: String,
    openMangaDexRandom: (() -> Unit)?,
    openMangaDexFollows: (() -> Unit)?,
) {
    val own = filters.garasu
    val genres = GenreFilters.of(filters)
    val sections = if (own != null) genres.sections else emptyList()
    val picks = genres.picks(filters)
    val setPicks = { new: Map<Genre, GenrePick> ->
        genres.setPicks(filters, new)
        onUpdate(filters)
    }
    val rows = filterRows(filters, genres, hasOperators = own != null)
    val replaced = if (own != null) genres.switch(filters) else null
    // What the source says right before its genres is about them. That some sites can't leave out genres isn't true
    // here: Garasu does it for them
    val note = (filters.list.getOrNull((sections.firstOrNull()?.index ?: 0) - 1) as? Filter.Header)?.name
        ?.takeUnless { "exclu" in it.lowercase() }

    var operator by rememberSaveable { mutableStateOf(GenrePick.ALL) }
    var find by rememberSaveable { mutableStateOf("") }

    val isTabletUi = isTabletUi()
    AdaptiveSheet(
        onDismissRequest = onDismissRequest,
        maxWidth = if (isTabletUi && sections.isNotEmpty()) 1400.dp else 640.dp,
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (isTabletUi) 46.dp else 40.dp) {
            Column {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onReset) {
                        Text(text = stringResource(MR.strings.action_reset))
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (onSave != null) {
                        IconButton(
                            onClick = {
                                if (own != null) genres.setPicks(filters, picks)
                                onSave()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = stringResource(MR.strings.action_save),
                            )
                        }
                    }
                    Button(
                        onClick = {
                            // Also those that the source's own filters had, which now mean what's shown here
                            if (own != null) genres.setPicks(filters, picks)
                            onFilter()
                            onDismissRequest()
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_filter))
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                BoxWithConstraints {
                    val twoPanes = isTabletUi && sections.isNotEmpty() && maxWidth >= 680.dp
                    val others: LazyListScope.() -> Unit = {
                        if (openMangaDexRandom != null && openMangaDexFollows != null) {
                            item(key = "mangadex") { MangaDexFilterHeader(openMangaDexRandom, openMangaDexFollows) }
                        }
                        if (savedSearches.isNotEmpty()) {
                            item(key = "saved") {
                                SavedSearchItem(
                                    savedSearches = savedSearches,
                                    onSavedSearch = onSavedSearch,
                                    onSavedSearchPress = onSavedSearchPress,
                                    onSavedSearchPressDesc = onSavedSearchPressDesc,
                                )
                            }
                        }
                        items(rows) { row -> FilterRow(row, replaced, startExpanded) { onUpdate(filters) } }
                        if (own != null) {
                            item(key = "results") {
                                ResultFilters(own.data) {
                                    own.data = it
                                    onUpdate(filters)
                                }
                            }
                        }
                    }
                    val controls = @Composable {
                        GenreControls(
                            picks = picks,
                            onPicks = setPicks,
                            operator = operator,
                            onOperator = { operator = it },
                            find = find,
                            onFind = { find = it },
                            note = note,
                        )
                    }
                    if (twoPanes) {
                        // As tall as what's in it, but without shrinking again while a genre is looked for
                        var tallest by remember(maxWidth) { mutableStateOf(0.dp) }
                        val density = LocalDensity.current
                        val lineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        Row(
                            modifier = Modifier
                                .heightIn(min = tallest)
                                .onSizeChanged { tallest = maxOf(tallest, with(density) { it.height.toDp() }) }
                                .drawBehind {
                                    val isRtl = layoutDirection == LayoutDirection.Rtl
                                    val x = size.width * if (isRtl) 1f - OTHERS_WIDTH else OTHERS_WIDTH
                                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                                },
                        ) {
                            LazyColumn(
                                modifier = Modifier.weight(OTHERS_WIDTH),
                                contentPadding = PaddingValues(vertical = 12.dp),
                                content = others,
                            )
                            Column(modifier = Modifier.weight(1f - OTHERS_WIDTH)) {
                                controls()
                                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                                    genreChips(sections, picks, setPicks, operator, find, MANY_GENRES_WIDE)
                                }
                            }
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                            others()
                            if (sections.isNotEmpty()) {
                                item(key = "genres") { controls() }
                                genreChips(
                                    sections,
                                    picks,
                                    setPicks,
                                    operator,
                                    find,
                                    if (startExpanded) MANY_GENRES_WIDE else MANY_GENRES,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The operator that a tap on a genre uses, what's picked so far, and a search field for the genres. */
@Composable
private fun GenreControls(
    picks: Map<Genre, GenrePick>,
    onPicks: (Map<Genre, GenrePick>) -> Unit,
    operator: GenrePick,
    onOperator: (GenrePick) -> Unit,
    find: String,
    onFind: (String) -> Unit,
    note: String?,
) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(KMR.strings.garasu_filter_genres),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (picks.isNotEmpty()) {
                TextButton(onClick = { onPicks(emptyMap()) }) {
                    Text(text = stringResource(KMR.strings.garasu_filter_clear))
                }
            }
        }
        if (note != null) Note(note)
        GlassSegmentedControl(
            options = listOf(
                stringResource(KMR.strings.garasu_filter_all_of),
                stringResource(KMR.strings.garasu_filter_any_of),
                stringResource(KMR.strings.garasu_filter_none_of),
            ),
            selectedIndex = operator.ordinal,
            onSelect = { onOperator(GenrePick.entries[it]) },
            modifier = Modifier.fillMaxWidth(),
            badges = GenrePick.entries.map { pick -> picks.count { it.value == pick } },
        )
        if (picks.isEmpty()) {
            Note(
                stringResource(
                    when (operator) {
                        GenrePick.ALL -> KMR.strings.garasu_filter_all_of_hint
                        GenrePick.ANY -> KMR.strings.garasu_filter_any_of_hint
                        GenrePick.NONE -> KMR.strings.garasu_filter_none_of_hint
                    },
                ),
            )
        } else {
            Text(
                text = genreExpression(picks),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val focusManager = LocalFocusManager.current
        OutlinedTextField(
            value = find,
            onValueChange = onFind,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(text = stringResource(KMR.strings.garasu_filter_find_genre)) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (find.isNotEmpty()) {
                    IconButton(onClick = { onFind("") }) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(KMR.strings.garasu_filter_clear),
                        )
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { focusManager.clearFocus() },
        )
    }
}

private fun LazyListScope.genreChips(
    sections: List<GenreSection>,
    picks: Map<Genre, GenrePick>,
    onPicks: (Map<Genre, GenrePick>) -> Unit,
    operator: GenrePick,
    find: String,
    limit: Int,
) {
    sections.forEachIndexed { index, section ->
        val matching = section.genres.filter { find.isBlank() || it.name.contains(find.trim(), ignoreCase = true) }
        if (matching.isEmpty()) return@forEachIndexed
        item(key = "genres-$index-${section.name}") {
            var showAll by rememberSaveable { mutableStateOf(false) }
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (sections.size > 1) Label(section.name)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Those that are picked are always there
                    val shown = if (showAll || matching.size <= limit * 5 / 4) {
                        matching
                    } else {
                        matching.filterIndexed { place, genre -> place < limit || genre in picks }
                    }
                    shown.forEach { genre ->
                        val pick = picks[genre]
                        FilterPill(
                            label = genre.name,
                            mark = when (pick) {
                                GenrePick.ALL -> Mark.AND
                                GenrePick.ANY -> Mark.OR
                                GenrePick.NONE -> Mark.NOT
                                null -> Mark.OFF
                            },
                            onClick = { onPicks(if (pick == operator) picks - genre else picks + (genre to operator)) },
                        )
                    }
                    if (shown.size < matching.size) {
                        TextButton(onClick = { showAll = true }) {
                            Text(text = stringResource(KMR.strings.garasu_filter_show_all, matching.size))
                        }
                    }
                }
            }
        }
    }
    val isFound = sections.any { section -> section.genres.any { it.name.contains(find.trim(), ignoreCase = true) } }
    if (!isFound) {
        item(key = "no-genre") {
            Note(
                text = stringResource(KMR.strings.garasu_filter_no_genre),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
    }
}

/** The picked genres as they're looked for: Action AND Isekai AND (Magic OR System) NOT Harem. */
@Composable
fun genreExpression(picks: Map<Genre, GenrePick>): AnnotatedString {
    val and = stringResource(KMR.strings.garasu_filter_and)
    val or = stringResource(KMR.strings.garasu_filter_or)
    val not = stringResource(KMR.strings.garasu_filter_not)
    val operatorStyle = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    val notStyle = operatorStyle.copy(color = MaterialTheme.colorScheme.error)
    fun names(pick: GenrePick) = picks.filterValues { it == pick }.keys.map { it.name }
    return buildAnnotatedString {
        val all = names(GenrePick.ALL)
        val any = names(GenrePick.ANY)
        all.forEachIndexed { index, name ->
            if (index > 0) withStyle(operatorStyle) { append(" $and ") }
            append(name)
        }
        if (any.isNotEmpty()) {
            if (all.isNotEmpty()) withStyle(operatorStyle) { append(" $and ") }
            val inBrackets = all.isNotEmpty() && any.size > 1
            if (inBrackets) append("(")
            any.forEachIndexed { index, name ->
                if (index > 0) withStyle(operatorStyle) { append(" $or ") }
                append(name)
            }
            if (inBrackets) append(")")
        }
        names(GenrePick.NONE).forEach { name ->
            if (length > 0) append(" ")
            withStyle(notStyle) { append("$not ") }
            append(name)
        }
    }
}

/** What Garasu can do with the titles that any source finds. */
@Composable
private fun ResultFilters(data: GarasuFilters.Data, onChange: (GarasuFilters.Data) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(stringResource(KMR.strings.garasu_filter_results))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterPill(
                label = stringResource(KMR.strings.garasu_filter_hide_library),
                mark = if (data.hideInLibrary) Mark.ON else Mark.OFF,
                onClick = { onChange(data.copy(hideInLibrary = !data.hideInLibrary)) },
            )
            FilterPill(
                label = stringResource(KMR.strings.garasu_filter_hide_opened),
                mark = if (data.hideOpened) Mark.ON else Mark.OFF,
                onClick = { onChange(data.copy(hideOpened = !data.hideOpened)) },
            )
        }
        FilterText(
            label = stringResource(KMR.strings.garasu_filter_without_words),
            value = data.withoutWords,
            placeholder = stringResource(KMR.strings.garasu_filter_without_words_hint),
            onChange = { onChange(data.copy(withoutWords = it)) },
        )
    }
}

/** Filters of the source that belong next to each other. */
private class FilterRow(val filters: List<Filter<*>>)

/** The source's filters other than its genres, with small ones of the same kind side by side. */
private fun filterRows(filters: FilterList, genres: GenreFilters, hasOperators: Boolean): List<FilterRow> {
    val shown = filters.list.filterIndexed { index, filter ->
        when {
            filter is GarasuFilters -> false
            !hasOperators -> true
            genres.isSection(index) || filter === genres.switch(filters) -> false
            // Shown with the genres
            filter is Filter.Header -> genres.sections.firstOrNull()?.index != index + 1
            // Only the choice between all and any is in there
            filter is Filter.Group<*> -> filter.state.isEmpty() || filter.state.any { it !== genres.switch(filters) }
            else -> true
        }
    }
    val rows = mutableListOf<MutableList<Filter<*>>>()
    shown.forEach { filter ->
        val before = rows.lastOrNull()?.last()
        when {
            filter is Filter.Separator -> if (before != null && before !is Filter.Separator) {
                rows.add(mutableListOf(filter))
            }
            filter is Filter.Text && before is Filter.Text && rows.last().size < 2 -> rows.last().add(filter)
            filter.isToggle && before?.isToggle == true -> rows.last().add(filter)
            else -> rows.add(mutableListOf(filter))
        }
    }
    if (rows.lastOrNull()?.last() is Filter.Separator) rows.removeAt(rows.lastIndex)
    return rows.map { FilterRow(it) }
}

private val Filter<*>.isToggle get() = this is Filter.CheckBox || this is Filter.TriState

@Composable
private fun FilterRow(row: FilterRow, replaced: Filter<*>?, startExpanded: Boolean, onUpdate: () -> Unit) {
    val first = row.filters.first()
    when {
        first is Filter.Separator -> HorizontalDivider(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        first.isToggle -> Toggles(
            filters = row.filters,
            startExpanded = startExpanded,
            onUpdate = onUpdate,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        first is Filter.Text -> Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            row.filters.filterIsInstance<Filter.Text>().forEach { filter ->
                FilterText(filter.name, filter.state, Modifier.weight(1f)) {
                    filter.state = it
                    onUpdate()
                }
            }
        }
        else -> SourceFilter(first, replaced, startExpanded, onUpdate)
    }
}

/** @param replaced the filter that isn't shown in a group, because the operators of the genres do its job. */
@Composable
private fun SourceFilter(filter: Filter<*>, replaced: Filter<*>?, startExpanded: Boolean, onUpdate: () -> Unit) {
    val padding = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    when (filter) {
        is Filter.Header -> if (filter.name.isNotBlank()) Note(filter.name, padding)
        is Filter.Separator -> Unit
        is Filter.CheckBox, is Filter.TriState -> Toggles(listOf(filter), startExpanded, onUpdate, padding)
        is Filter.Text -> FilterText(filter.name, filter.state, padding.fillMaxWidth()) {
            filter.state = it
            onUpdate()
        }
        is Filter.AutoComplete -> AutoCompleteItem(
            name = filter.name,
            state = filter.state.toImmutableList(),
            hint = filter.hint,
            values = filter.values.toImmutableList(),
            skipAutoFillTags = filter.skipAutoFillTags.toImmutableList(),
            validPrefixes = filter.validPrefixes.toImmutableList(),
        ) {
            filter.state = it
            onUpdate()
        }
        is Filter.Select<*> -> {
            val options = filter.values.map { it.toString() }
            val onSelect = { index: Int ->
                filter.state = index
                onUpdate()
            }
            // Everything at a glance, unless it would take half of the screen
            val isShort = options.size <= MANY_OPTIONS && options.sumOf { it.length + 6 } <= 260
            if (isShort && options.none { it.isBlank() }) {
                Labelled(filter.name, padding) {
                    options.forEachIndexed { index, option ->
                        FilterPill(
                            label = option,
                            mark = if (index == filter.state) Mark.ON else Mark.OFF,
                            onClick = { onSelect(index) },
                        )
                    }
                }
            } else {
                SelectItem(
                    label = filter.name,
                    options = filter.values,
                    selectedIndex = filter.state,
                    onSelect = onSelect,
                )
            }
        }
        is Filter.Sort -> Labelled(filter.name, padding) {
            filter.values.forEachIndexed { index, option ->
                val ascending = filter.state?.takeIf { it.index == index }?.ascending
                FilterPill(
                    label = option,
                    mark = if (ascending != null) Mark.ON else Mark.OFF,
                    icon = when (ascending) {
                        true -> Icons.Default.ArrowUpward
                        false -> Icons.Default.ArrowDownward
                        null -> null
                    },
                    onClick = {
                        filter.state = Filter.Sort.Selection(
                            index = index,
                            ascending = if (ascending != null) !ascending else filter.state?.ascending ?: true,
                        )
                        onUpdate()
                    },
                )
            }
        }
        is Filter.Group<*> -> {
            val inner = filter.state.filterIsInstance<Filter<*>>().filter { it !== replaced }
            Column {
                if (filter.name.isNotBlank()) {
                    Label(filter.name, Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
                }
                if (inner.all { it.isToggle }) {
                    Toggles(inner, startExpanded, onUpdate, padding)
                } else {
                    inner.forEach { SourceFilter(it, replaced, startExpanded, onUpdate) }
                }
            }
        }
    }
}

/** Check boxes, and those that can also leave something out, which a second tap does. */
@Composable
private fun Toggles(filters: List<Filter<*>>, startExpanded: Boolean, onUpdate: () -> Unit, modifier: Modifier) {
    var showAll by rememberSaveable { mutableStateOf(startExpanded) }
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val shown = if (showAll || filters.size <= MANY_GENRES * 5 / 4) {
            filters
        } else {
            filters.filterIndexed { index, filter ->
                index < MANY_GENRES ||
                    (filter is Filter.CheckBox && filter.state) ||
                    (filter is Filter.TriState && !filter.isIgnored())
            }
        }
        shown.forEach { filter ->
            when (filter) {
                is Filter.CheckBox -> FilterPill(
                    label = filter.name,
                    mark = if (filter.state) Mark.ON else Mark.OFF,
                    onClick = {
                        filter.state = !filter.state
                        onUpdate()
                    },
                )
                is Filter.TriState -> FilterPill(
                    label = filter.name,
                    mark = when {
                        filter.isIncluded() -> Mark.ON
                        filter.isExcluded() -> Mark.NOT
                        else -> Mark.OFF
                    },
                    onClick = {
                        filter.state = when {
                            filter.isIncluded() -> Filter.TriState.STATE_EXCLUDE
                            filter.isExcluded() -> Filter.TriState.STATE_IGNORE
                            else -> Filter.TriState.STATE_INCLUDE
                        }
                        onUpdate()
                    },
                )
                else -> Unit
            }
        }
        if (shown.size < filters.size) {
            TextButton(onClick = { showAll = true }) {
                Text(text = stringResource(KMR.strings.garasu_filter_show_all, filters.size))
            }
        }
    }
}

@Composable
private fun Labelled(label: String, modifier: Modifier = Modifier, pills: @Composable () -> Unit) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (label.isNotBlank()) Label(label)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            pills()
        }
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun FilterText(
    label: String,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    placeholder: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder = placeholder?.let { { Text(text = it) } },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
    )
}

/** What a pill says about its filter. */
private enum class Mark { OFF, ON, AND, OR, NOT }

@Composable
private fun FilterPill(label: String, mark: Mark, onClick: () -> Unit, icon: ImageVector? = null) {
    val colorScheme = MaterialTheme.colorScheme
    val container = when (mark) {
        Mark.OFF -> colorScheme.onSurface.copy(alpha = 0.07f)
        Mark.ON, Mark.AND -> colorScheme.primary
        Mark.OR -> colorScheme.primary.copy(alpha = 0.18f)
        Mark.NOT -> colorScheme.error.copy(alpha = 0.16f)
    }
    val content = when (mark) {
        Mark.OFF -> colorScheme.onSurface
        Mark.ON, Mark.AND -> colorScheme.onPrimary
        Mark.OR -> colorScheme.primary
        Mark.NOT -> colorScheme.error
    }
    val operator = when (mark) {
        Mark.AND -> stringResource(KMR.strings.garasu_filter_and)
        Mark.OR -> stringResource(KMR.strings.garasu_filter_or)
        Mark.NOT -> stringResource(KMR.strings.garasu_filter_not)
        Mark.OFF, Mark.ON -> null
    }
    // With the space of a tablet, easier to hit
    val isLarge = isTabletUi()
    val textStyle = MaterialTheme.typography.labelLarge
        .let { if (isLarge) it.copy(fontSize = 16.sp, lineHeight = 22.sp) else it }
    Surface(
        selected = mark != Mark.OFF,
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = if (isLarge) 42.dp else 36.dp)
            .semantics { if (operator != null) stateDescription = operator },
        shape = CircleShape,
        color = container,
        contentColor = content,
        border = when (mark) {
            Mark.OR -> BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.6f))
            Mark.NOT -> BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.6f))
            else -> BorderStroke(1.dp, Color.Transparent)
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (isLarge) 18.dp else 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val start = icon ?: when (mark) {
                Mark.ON -> Icons.Outlined.Check
                Mark.NOT -> Icons.Outlined.Block
                else -> null
            }
            if (start != null) Icon(start, contentDescription = null, modifier = Modifier.size(16.dp))
            if (operator != null && mark != Mark.NOT) {
                Text(
                    text = operator,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = label,
                modifier = Modifier.widthIn(max = 280.dp),
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** How much of a tablet's window the filters other than the genres get. */
private const val OTHERS_WIDTH = 0.4f

/** From how many genres on they aren't all shown at once, on a phone and with more space. */
private const val MANY_GENRES = 32
private const val MANY_GENRES_WIDE = 160

/** From how many options on a choice is a menu. */
private const val MANY_OPTIONS = 16
