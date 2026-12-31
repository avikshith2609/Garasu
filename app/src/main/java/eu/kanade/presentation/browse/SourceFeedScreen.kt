package eu.kanade.presentation.browse

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.browse.components.BrowseSourceComfortableGridItem
import eu.kanade.presentation.browse.components.BrowseSourceLoadingItem
import eu.kanade.presentation.browse.components.GlobalSearchCardRow
import eu.kanade.presentation.browse.components.GlobalSearchErrorResultItem
import eu.kanade.presentation.browse.components.GlobalSearchLoadingResultItem
import eu.kanade.presentation.browse.components.GlobalSearchResultItem
import eu.kanade.presentation.browse.components.bulkSelectionButton
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.BulkSelectionToolbar
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.library.components.CommonMangaItemDefaults
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteScreenModel
import eu.kanade.tachiyomi.ui.browse.source.feed.BrowseMore
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.glass.GlassExtendedFab
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.plus

sealed class SourceFeedUI {
    abstract val id: Long

    abstract val title: Any

    abstract val results: List<Manga>?

    abstract fun withResults(results: List<Manga>?): SourceFeedUI

    data class Latest(override val results: List<Manga>?) : SourceFeedUI() {
        override val id: Long = -1
        override val title: StringResource
            get() = MR.strings.latest

        override fun withResults(results: List<Manga>?): SourceFeedUI {
            return copy(results = results)
        }
    }
    data class Browse(override val results: List<Manga>?) : SourceFeedUI() {
        override val id: Long = -2
        override val title: StringResource
            get() = MR.strings.browse

        override fun withResults(results: List<Manga>?): SourceFeedUI {
            return copy(results = results)
        }
    }
    data class SourceSavedSearch(
        val feed: FeedSavedSearch,
        val savedSearch: SavedSearch,
        override val results: List<Manga>?,
    ) : SourceFeedUI() {
        override val id: Long
            get() = feed.id

        override val title: String
            get() = savedSearch.name

        override fun withResults(results: List<Manga>?): SourceFeedUI {
            return copy(results = results)
        }
    }
}

@Composable
fun SourceFeedScreen(
    name: String,
    isLoading: Boolean,
    items: ImmutableList<SourceFeedUI>,
    hasFilters: Boolean,
    onFabClick: () -> Unit,
    onClickBrowse: () -> Unit,
    onClickLatest: () -> Unit,
    onClickSavedSearch: (SavedSearch) -> Unit,
    // KMK -->
    // onClickDelete: (FeedSavedSearch) -> Unit,
    onLongClickFeed: (SourceFeedUI.SourceSavedSearch) -> Unit,
    // KMK <--
    onClickManga: (Manga) -> Unit,
    onClickSearch: (String) -> Unit,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    getMangaState: @Composable (Manga) -> State<Manga>,
    // KMK -->
    navigateUp: () -> Unit,
    onWebViewClick: (() -> Unit)?,
    onToggleIncognito: () -> Unit,
    onSourceSettingClick: (() -> Unit?)?,
    onSortFeedClick: (() -> Unit)?,
    onLongClickManga: (Manga) -> Unit,
    bulkFavoriteScreenModel: BulkFavoriteScreenModel,
    columns: GridCells,
    browseMore: BrowseMore,
    onLoadMore: () -> Unit,
    // KMK <--
) {
    // KMK -->
    val bulkFavoriteState by bulkFavoriteScreenModel.state.collectAsState()
    // KMK <--

    Scaffold(
        topBar = { scrollBehavior ->
            // KMK -->
            if (bulkFavoriteState.selectionMode) {
                BulkSelectionToolbar(
                    selectedCount = bulkFavoriteState.selection.size,
                    isRunning = bulkFavoriteState.isRunning,
                    onClickClearSelection = bulkFavoriteScreenModel::toggleSelectionMode,
                    onChangeCategoryClick = bulkFavoriteScreenModel::addFavorite,
                    onSelectAll = {
                        items.mapNotNull { it.results }
                            .flatten()
                            .forEach { bulkFavoriteScreenModel.select(it) }
                    },
                    onReverseSelection = {
                        items.mapNotNull { it.results }
                            .flatten()
                            .let { bulkFavoriteScreenModel.reverseSelection(it) }
                    },
                )
            } else {
                // KMK <--
                SourceFeedToolbar(
                    title = name,
                    searchQuery = searchQuery,
                    onSearchQueryChange = onSearchQueryChange,
                    scrollBehavior = scrollBehavior,
                    onClickSearch = onClickSearch,
                    // KMK -->
                    navigateUp = navigateUp,
                    onWebViewClick = onWebViewClick,
                    onToggleIncognito = onToggleIncognito,
                    onSourceSettingClick = onSourceSettingClick,
                    onSortFeedClick = onSortFeedClick,
                    toggleSelectionMode = bulkFavoriteScreenModel::toggleSelectionMode,
                    isRunning = bulkFavoriteState.isRunning,
                    // KMK <--
                )
            }
        },
        floatingActionButton = {
            // KMK -->
            // KMK -->
            // Garasu: a capsule of glass (was SmallExtendedFloatingActionButton)
            GlassExtendedFab(
                // KMK <--
                text = {
                    Text(
                        text = if (hasFilters) {
                            stringResource(MR.strings.action_filter)
                        } else {
                            stringResource(SYMR.strings.saved_searches)
                        },
                    )
                },
                icon = { Icon(Icons.Outlined.FilterList, contentDescription = "") },
                onClick = onFabClick,
            )
            // KMK <--
        },
    ) { paddingValues ->
        Crossfade(targetState = isLoading, label = "source_feed") { state ->
            when (state) {
                true -> LoadingScreen()
                false -> {
                    SourceFeedList(
                        items = items,
                        paddingValues = paddingValues,
                        getMangaState = getMangaState,
                        onClickBrowse = onClickBrowse,
                        onClickLatest = onClickLatest,
                        onClickSavedSearch = onClickSavedSearch,
                        // KMK -->
                        // onClickDelete = onClickDelete,
                        onLongClickFeed = onLongClickFeed,
                        // KMK <--
                        onClickManga = onClickManga,
                        // KMK -->
                        onLongClickManga = onLongClickManga,
                        selection = bulkFavoriteState.selection,
                        columns = columns,
                        browseMore = browseMore,
                        onLoadMore = onLoadMore,
                        // KMK <--
                    )
                }
            }
        }
    }
}

@Composable
fun SourceFeedList(
    items: ImmutableList<SourceFeedUI>,
    paddingValues: PaddingValues,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickBrowse: () -> Unit,
    onClickLatest: () -> Unit,
    onClickSavedSearch: (SavedSearch) -> Unit,
    // KMK -->
    // onClickDelete: (FeedSavedSearch) -> Unit,
    onLongClickFeed: (SourceFeedUI.SourceSavedSearch) -> Unit,
    // KMK <--
    onClickManga: (Manga) -> Unit,
    // KMK -->
    onLongClickManga: (Manga) -> Unit,
    selection: List<Manga>,
    columns: GridCells,
    browseMore: BrowseMore,
    onLoadMore: () -> Unit,
    // KMK <--
) {
    // KMK -->
    // Garasu: the source's titles are a grid down to the end of the screen and on (was one row of them)
    val rows = items.filter { it !is SourceFeedUI.Browse }
    val browse = items.firstOrNull { it is SourceFeedUI.Browse }
    val gridState = rememberLazyGridState()
    val isNearEnd by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layout.totalItemsCount - LOAD_MORE_BEFORE
        }
    }
    LaunchedEffect(isNearEnd, browseMore) {
        if (isNearEnd && browseMore == BrowseMore.READY) onLoadMore()
    }
    LazyVerticalGrid(
        columns = columns,
        state = gridState,
        contentPadding = paddingValues + topSmallPaddingValues + PaddingValues(horizontal = GridPadding),
        verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
        horizontalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridHorizontalSpacer),
    ) {
        (rows + listOfNotNull(browse)).forEach { item ->
            item(
                key = "source-feed-${item.id}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                GlobalSearchResultItem(
                    modifier = Modifier
                        .animateItem(fadeInSpec = null, fadeOutSpec = null)
                        .outOfGridPadding(),
                    title = if (item !is SourceFeedUI.SourceSavedSearch) {
                        stringResource(item.title as StringResource)
                    } else {
                        item.title
                    },
                    subtitle = null,
                    onLongClick = if (item is SourceFeedUI.SourceSavedSearch) {
                        { onLongClickFeed(item) }
                    } else {
                        null
                    },
                    onClick = when (item) {
                        is SourceFeedUI.Browse -> onClickBrowse
                        is SourceFeedUI.Latest -> onClickLatest
                        is SourceFeedUI.SourceSavedSearch -> {
                            { onClickSavedSearch(item.savedSearch) }
                        }
                    },
                ) {
                    if (item !is SourceFeedUI.Browse || item.results.isNullOrEmpty()) {
                        SourceFeedItem(
                            item = item,
                            getMangaState = { getMangaState(it) },
                            onClickManga = onClickManga,
                            onLongClickManga = onLongClickManga,
                            selection = selection,
                        )
                    }
                }
            }
        }
        items(
            items = browse?.results.orEmpty(),
            key = { "source-title-${it.id}" },
        ) {
            val manga by getMangaState(it)
            BrowseSourceComfortableGridItem(
                manga = manga,
                metadata = null,
                onClick = { onClickManga(manga) },
                onLongClick = { onLongClickManga(manga) },
                isSelected = selection.fastAny { selected -> selected.id == manga.id },
                usePanoramaCover = false,
            )
        }
        if (browseMore == BrowseMore.LOADING) {
            item(key = "source-more", span = { GridItemSpan(maxLineSpan) }) { BrowseSourceLoadingItem() }
        } else if (browseMore == BrowseMore.FAILED) {
            item(key = "source-more-failed", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = stringResource(KMR.strings.garasu_browse_more_failed))
                    TextButton(onClick = onLoadMore) { Text(text = stringResource(MR.strings.action_retry)) }
                }
            }
        }
    }
    // KMK <--
}

// KMK -->
private val GridPadding = 8.dp

/** How many titles before the end the next ones are loaded. */
private const val LOAD_MORE_BEFORE = 24

/** For what scrolls sideways in a grid: from edge to edge, not only within the grid's padding. */
private fun Modifier.outOfGridPadding() = layout { measurable, constraints ->
    val padding = GridPadding.roundToPx()
    val width = constraints.maxWidth + 2 * padding
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-padding, 0) }
}
// KMK <--

@Composable
fun SourceFeedItem(
    item: SourceFeedUI,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickManga: (Manga) -> Unit,
    // KMK -->
    onLongClickManga: (Manga) -> Unit,
    selection: List<Manga>,
    // KMK <--
) {
    val results = item.results
    when {
        results == null -> {
            GlobalSearchLoadingResultItem()
        }
        results.isEmpty() -> {
            GlobalSearchErrorResultItem(message = stringResource(MR.strings.no_results_found))
        }
        else -> {
            GlobalSearchCardRow(
                titles = item.results.orEmpty(),
                getManga = getMangaState,
                onClick = onClickManga,
                // KMK -->
                onLongClick = onLongClickManga,
                selection = selection,
                // About as wide as in the grid below
                coverWidth = if (isTabletUi()) 128.dp else 96.dp,
                // KMK <--
            )
        }
    }
}

@Composable
fun SourceFeedToolbar(
    title: String,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    onClickSearch: (String) -> Unit,
    // KMK -->
    navigateUp: () -> Unit,
    onWebViewClick: (() -> Unit)?,
    onToggleIncognito: () -> Unit,
    onSourceSettingClick: (() -> Unit?)?,
    onSortFeedClick: (() -> Unit)?,
    toggleSelectionMode: () -> Unit,
    isRunning: Boolean,
    // KMK <--
) {
    SearchToolbar(
        titleContent = { AppBarTitle(title) },
        searchQuery = searchQuery,
        onChangeSearchQuery = onSearchQueryChange,
        onSearch = onClickSearch,
        // KMK -->
        navigateUp = navigateUp,
        onClickCloseSearch = navigateUp,
        // KMK <--
        scrollBehavior = scrollBehavior,
        placeholderText = stringResource(MR.strings.action_search_hint),
        // KMK -->
        actions = {
            AppBarActions(
                actions = persistentListOf<AppBar.AppBarAction>().builder().apply {
                    add(bulkSelectionButton(isRunning, toggleSelectionMode))

                    onWebViewClick?.let { func ->
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_web_view),
                                onClick = { func() },
                                icon = Icons.Outlined.Public,
                            ),
                        )
                    }

                    // KMK -->
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.pref_incognito_mode),
                            onClick = onToggleIncognito,
                        ),
                    )
                    // KMK <--

                    onSortFeedClick?.let { func ->
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(KMR.strings.action_sort_feed),
                                onClick = { func() },
                            ),
                        )
                    }

                    onSourceSettingClick?.let { func ->
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.label_settings),
                                onClick = { func() },
                            ),
                        )
                    }
                }
                    .build(),
            )
        },
        // KMK <--
    )
}
