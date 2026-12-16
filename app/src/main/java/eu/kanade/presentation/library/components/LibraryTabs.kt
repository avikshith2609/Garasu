package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import eu.kanade.presentation.category.visualName
import tachiyomi.domain.category.model.Category
import tachiyomi.presentation.core.glass.GlassPillTabs

@Composable
internal fun LibraryTabs(
    categories: List<Category>,
    pagerState: PagerState,
    getItemCountForCategory: (Category) -> Int?,
    onTabItemClick: (Int) -> Unit,
) {
    val currentPageIndex = pagerState.currentPage.coerceAtMost(categories.lastIndex)
    Column(modifier = Modifier.zIndex(2f)) {
        // KMK -->
        // Garasu: the categories as glass pills, as in Tachimanga
        GlassPillTabs(
            labels = categories.map { it.visualName },
            badges = categories.map { getItemCountForCategory(it) },
            selectedIndex = currentPageIndex,
            onSelect = onTabItemClick,
        )
        // KMK <--
    }
}
