package eu.kanade.tachiyomi.ui.libraryUpdateError

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.presentation.util.OnScreenEffect
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.toast
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class LibraryUpdateErrorScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { LibraryUpdateErrorScreenModel() }
        val state by screenModel.state.collectAsState()
        // KMK -->
        val context = LocalContext.current
        // Garasu: update only the given titles again; the ones that succeed drop off this list
        val retry: (List<Long>) -> Unit = { ids ->
            val mangaIds = ids.distinct()
            if (mangaIds.isNotEmpty()) {
                val started = LibraryUpdateJob.startNow(context, mangaIds = mangaIds)
                // The banner at the top already says the library is updating
                val bannerShown = Injekt.get<LibraryPreferences>().showUpdatingProgressBanner.get()
                if (!started || !bannerShown) {
                    context.toast(
                        if (started) {
                            context.pluralStringResource(
                                KMR.plurals.garasu_updating_titles,
                                mangaIds.size,
                                mangaIds.size,
                            )
                        } else {
                            context.stringResource(MR.strings.update_already_running)
                        },
                    )
                }
            }
        }
        // Garasu: this page shows what the notification is about
        val dismiss = { context.cancelNotification(Notifications.ID_LIBRARY_ERROR) }
        OnScreenEffect(onHidden = dismiss, onShown = dismiss)
        // KMK <--

        LibraryUpdateErrorScreen(
            state = state,
            onClick = { item ->
                navigator.push(MigrationConfigScreen(item.error.mangaId))
            },
            onClickCover = { item -> navigator.push(MangaScreen(item.error.mangaId)) },
            onMultiMigrateClicked = {
                navigator.push(MigrationConfigScreen(state.selected.map { it.error.mangaId }))
            },
            onSelectAll = screenModel::toggleAllSelection,
            onInvertSelection = screenModel::invertSelection,
            onErrorsDelete = screenModel::deleteSelected,
            onErrorDelete = screenModel::delete,
            onErrorSelected = screenModel::toggleSelection,
            navigateUp = navigator::pop,
            // KMK -->
            onRetryAll = { retry(state.items.map { it.error.mangaId }) },
            onRetrySelected = {
                retry(state.selected.map { it.error.mangaId })
                screenModel.toggleAllSelection(false)
            },
            // KMK <--
        )
    }
}
