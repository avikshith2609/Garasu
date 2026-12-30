package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.runtime.Composable
import eu.kanade.presentation.browse.GarasuFilterSheet
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.collections.immutable.ImmutableList
import tachiyomi.domain.source.model.EXHSavedSearch

@Composable
fun SourceFilterDialog(
    onDismissRequest: () -> Unit,
    filters: FilterList,
    onReset: () -> Unit,
    onFilter: () -> Unit,
    onUpdate: (FilterList) -> Unit,
    // SY -->
    startExpanded: Boolean,
    savedSearches: ImmutableList<EXHSavedSearch>,
    onSave: () -> Unit,
    onSavedSearch: (EXHSavedSearch) -> Unit,
    onSavedSearchPress: (EXHSavedSearch) -> Unit,
    // KMK -->
    onSavedSearchPressDesc: String,
    shouldShowSavingButton: Boolean = true,
    // KMK <--
    openMangaDexRandom: (() -> Unit)?,
    openMangaDexFollows: (() -> Unit)?,
    // SY <--
) {
    // KMK -->
    // Garasu's own (was a list of the filters one below the other)
    GarasuFilterSheet(
        onDismissRequest = onDismissRequest,
        filters = filters,
        onReset = onReset,
        onFilter = onFilter,
        onUpdate = onUpdate,
        startExpanded = startExpanded,
        savedSearches = savedSearches,
        onSave = onSave.takeIf { shouldShowSavingButton },
        onSavedSearch = onSavedSearch,
        onSavedSearchPress = onSavedSearchPress,
        onSavedSearchPressDesc = onSavedSearchPressDesc,
        openMangaDexRandom = openMangaDexRandom,
        openMangaDexFollows = openMangaDexFollows,
    )
    // KMK <--
}
