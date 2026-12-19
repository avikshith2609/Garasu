package eu.kanade.presentation.libraryUpdateError

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.libraryUpdateError.components.LibraryUpdateErrorUiModel
import eu.kanade.presentation.libraryUpdateError.components.libraryUpdateErrorUiItems
import eu.kanade.presentation.manga.components.Button
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorItem
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreenState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassExtendedFab
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import kotlin.time.Duration.Companion.seconds

@Composable
fun LibraryUpdateErrorScreen(
    state: LibraryUpdateErrorScreenState,
    onClick: (LibraryUpdateErrorItem) -> Unit,
    onClickCover: (LibraryUpdateErrorItem) -> Unit,
    onMultiMigrateClicked: () -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onErrorsDelete: () -> Unit,
    onErrorDelete: (Long) -> Unit,
    onErrorSelected: (LibraryUpdateErrorItem, Boolean, Boolean) -> Unit,
    navigateUp: () -> Unit,
    // KMK -->
    onRetryAll: () -> Unit,
    onRetrySelected: () -> Unit,
    // KMK <--
) {
    BackHandler(enabled = state.selectionMode, onBack = { onSelectAll(false) })

    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val uiModels = remember(state) { state.getUiModel() }
    val headerIndexes = remember(state) {
        uiModels.withIndex()
            .filter { it.value is LibraryUpdateErrorUiModel.Header }
            .map { it.index }
    }

    val enableScrollToTop by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0
        }
    }

    val enableScrollToBottom by remember(listState) {
        derivedStateOf {
            listState.canScrollForward
        }
    }

    val enableScrollToPrevious by remember(headerIndexes, listState) {
        derivedStateOf {
            headerIndexes.any { it < listState.firstVisibleItemIndex }
        }
    }
    val enableScrollToNext by remember(headerIndexes, listState) {
        derivedStateOf {
            headerIndexes.any { it > listState.firstVisibleItemIndex }
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            LibraryUpdateErrorAppBar(
                title = stringResource(
                    KMR.strings.label_library_update_errors,
                    state.items.size,
                ),
                itemCnt = state.items.size,
                navigateUp = navigateUp,
                selectedCount = state.selected.size,
                onClickUnselectAll = { onSelectAll(false) },
                onClickSelectAll = { onSelectAll(true) },
                onClickInvertSelection = onInvertSelection,
                onClickDeleteErrors = onErrorsDelete,
                scrollBehavior = scrollBehavior,
            )
        },
        // KMK -->
        // Garasu: one glass button updates the failed titles again (or only the selected ones)
        floatingActionButton = {
            if (state.items.isNotEmpty()) {
                GlassExtendedFab(
                    text = {
                        Text(
                            text = stringResource(
                                if (state.selectionMode) {
                                    KMR.strings.garasu_update_errors_retry_selected
                                } else {
                                    KMR.strings.garasu_update_errors_retry
                                },
                            ),
                        )
                    },
                    icon = { Icon(imageVector = Icons.Outlined.Refresh, contentDescription = null) },
                    onClick = if (state.selectionMode) onRetrySelected else onRetryAll,
                    containerColor = MaterialTheme.colorScheme.primary,
                )
            }
        },
        floatingActionButtonPosition = FabPosition.Center,
        // KMK <--
        bottomBar = {
            LibraryUpdateErrorBottomBar(
                selected = state.selected,
                onMultiMigrateClicked = onMultiMigrateClicked,
                enableScrollToTop = enableScrollToTop,
                enableScrollToBottom = enableScrollToBottom,
                scrollToTop = {
                    scope.launch {
                        listState.scrollToItem(0)
                    }
                },
                scrollToBottom = {
                    scope.launch {
                        listState.scrollToItem(state.items.size - 1)
                    }
                },
                enableScrollToPrevious = enableScrollToTop && enableScrollToPrevious,
                enableScrollToNext = enableScrollToBottom && enableScrollToNext,
                scrollToPrevious = {
                    scope.launch {
                        listState.scrollToItem(
                            headerIndexes
                                .filter { it < listState.firstVisibleItemIndex }
                                .maxOrNull() ?: 0,
                        )
                    }
                },
                scrollToNext = {
                    scope.launch {
                        listState.scrollToItem(
                            headerIndexes
                                .filter { it > listState.firstVisibleItemIndex }
                                .minOrNull() ?: 0,
                        )
                    }
                },
            )
        },
    ) { contentPadding ->
        when {
            state.isLoading -> LoadingScreen(modifier = Modifier.padding(contentPadding))
            state.items.isEmpty() -> EmptyScreen(
                message = stringResource(KMR.strings.info_empty_library_update_errors),
                modifier = Modifier.padding(contentPadding),
            )

            else -> {
                FastScrollLazyColumn(
                    // Using modifier instead of contentPadding so we can use stickyHeader
                    // KMK -->
                    // Garasu: the list runs under the floating glass bar and button
                    modifier = Modifier.padding(top = contentPadding.calculateTopPadding()),
                    state = listState,
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 80.dp),
                    // KMK <--
                ) {
                    libraryUpdateErrorUiItems(
                        uiModels = uiModels,
                        selectionMode = state.selectionMode,
                        onErrorSelected = onErrorSelected,
                        onClick = onClick,
                        onClickCover = onClickCover,
                        onDelete = onErrorDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryUpdateErrorBottomBar(
    modifier: Modifier = Modifier,
    selected: List<LibraryUpdateErrorItem>,
    onMultiMigrateClicked: () -> Unit,
    enableScrollToTop: Boolean,
    enableScrollToBottom: Boolean,
    scrollToTop: () -> Unit,
    scrollToBottom: () -> Unit,
    enableScrollToPrevious: Boolean,
    enableScrollToNext: Boolean,
    scrollToPrevious: () -> Unit,
    scrollToNext: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // KMK -->
    // Garasu: a floating glass bar, like the selection bar elsewhere
    GlassSurface(
        modifier = modifier
            .padding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues())
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 640.dp),
        style = GlassDefaults.bar(),
        cornerRadius = 30.dp,
        shadowElevation = 10.dp,
    ) {
        // KMK <--
        val haptic = LocalHapticFeedback.current
        val confirm = remember { mutableStateListOf(false, false, false, false, false) }
        var resetJob by remember { mutableStateOf<Job?>(null) }
        val onLongClickItem: (Int) -> Unit = { toConfirmIndex ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            confirm.indices.forEach { i -> confirm[i] = i == toConfirmIndex }
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(1.seconds)
                if (isActive) confirm[toConfirmIndex] = false
            }
        }
        Row(
            modifier = Modifier
                // KMK -->
                .padding(horizontal = 8.dp, vertical = 6.dp),
            // KMK <--
        ) {
            Button(
                title = stringResource(KMR.strings.action_scroll_to_top),
                icon = Icons.Outlined.VerticalAlignTop,
                toConfirm = confirm[0],
                onLongClick = { onLongClickItem(0) },
                onClick = if (enableScrollToTop) {
                    scrollToTop
                } else {
                    {}
                },
                enabled = enableScrollToTop,
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_previous),
                icon = Icons.Outlined.ArrowUpward,
                toConfirm = confirm[1],
                onLongClick = { onLongClickItem(1) },
                onClick = if (enableScrollToPrevious) {
                    scrollToPrevious
                } else {
                    {}
                },
                enabled = enableScrollToPrevious,
            )
            Button(
                title = stringResource(MR.strings.migrate),
                icon = Icons.Outlined.FindReplace,
                toConfirm = confirm[2],
                onLongClick = { onLongClickItem(2) },
                onClick = if (selected.isNotEmpty()) {
                    onMultiMigrateClicked
                } else {
                    {}
                },
                enabled = selected.isNotEmpty(),
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_next),
                icon = Icons.Outlined.ArrowDownward,
                toConfirm = confirm[3],
                onLongClick = { onLongClickItem(3) },
                onClick = if (enableScrollToNext) {
                    scrollToNext
                } else {
                    {}
                },
                enabled = enableScrollToNext,
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_bottom),
                icon = Icons.Outlined.VerticalAlignBottom,
                toConfirm = confirm[4],
                onLongClick = { onLongClickItem(4) },
                onClick = if (enableScrollToBottom) {
                    scrollToBottom
                } else {
                    {}
                },
                enabled = enableScrollToBottom,
            )
        }
    }
}

@Composable
private fun LibraryUpdateErrorAppBar(
    title: String,
    itemCnt: Int,
    navigateUp: () -> Unit,
    selectedCount: Int,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
    onClickDeleteErrors: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    AppBar(
        title = title,
        navigateUp = navigateUp,
        actions = {
            if (itemCnt > 0) {
                AppBarActions(
                    persistentListOf(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_select_all),
                            icon = Icons.Outlined.SelectAll,
                            onClick = onClickSelectAll,
                        ),
                    ),
                )
            }
        },
        actionModeCounter = selectedCount,
        onCancelActionMode = onClickUnselectAll,
        actionModeActions = {
            AppBarActions(
                persistentListOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_delete),
                        icon = Icons.Outlined.DeleteOutline,
                        onClick = onClickDeleteErrors,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = Icons.Outlined.SelectAll,
                        onClick = onClickSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = Icons.Outlined.FlipToBack,
                        onClick = onClickInvertSelection,
                    ),
                ),
            )
        },
        scrollBehavior = scrollBehavior,
    )
}
