package eu.kanade.presentation.more

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.GroupedCard
import eu.kanade.presentation.components.GroupedListColors
import eu.kanade.presentation.components.GroupedRow
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
/**
 * Garasu's More tab, as in Tachimanga: rounded groups with coloured icon tiles, the settings
 * categories right here rather than a page away.
 */
@Composable
fun GarasuMoreScreen(
    downloadQueueStateProvider: () -> DownloadQueueState,
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    showNavUpdates: Boolean,
    showNavHistory: Boolean,
    onClickSettings: (SettingsScreen.Destination?) -> Unit,
    onClickInsights: () -> Unit,
    onClickDownloads: () -> Unit,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickLibraryUpdateErrors: () -> Unit,
    onClickUpdates: () -> Unit,
    onClickHistory: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.label_more),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        LazyColumn(contentPadding = contentPadding) {
            item(key = "modes") {
                GroupedCard {
                    GroupedRow(
                        title = stringResource(MR.strings.label_downloaded_only),
                        subtitle = stringResource(MR.strings.downloaded_only_summary),
                        icon = Icons.Outlined.CloudOff,
                        tint = GroupedListColors.Gray,
                        onClick = { onDownloadedOnlyChange(!downloadedOnly) },
                        trailing = { Switch(checked = downloadedOnly, onCheckedChange = onDownloadedOnlyChange) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_incognito_mode),
                        subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                        icon = Icons.Outlined.VisibilityOff,
                        tint = GroupedListColors.Indigo,
                        showDivider = false,
                        onClick = { onIncognitoModeChange(!incognitoMode) },
                        trailing = { Switch(checked = incognitoMode, onCheckedChange = onIncognitoModeChange) },
                    )
                }
            }

            item(key = "settings") {
                GroupedCard {
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_appearance),
                        icon = Icons.Outlined.Palette,
                        tint = GroupedListColors.Blue,
                        onClick = { onClickSettings(SettingsScreen.Destination.Appearance) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_library),
                        icon = Icons.Outlined.CollectionsBookmark,
                        tint = GroupedListColors.Orange,
                        onClick = { onClickSettings(SettingsScreen.Destination.Library) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_reader),
                        icon = Icons.AutoMirrored.Outlined.ChromeReaderMode,
                        tint = GroupedListColors.Green,
                        onClick = { onClickSettings(SettingsScreen.Destination.Reader) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_downloads),
                        icon = Icons.Outlined.GetApp,
                        tint = GroupedListColors.Teal,
                        onClick = { onClickSettings(SettingsScreen.Destination.Downloads) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_tracking),
                        icon = Icons.Outlined.Sync,
                        tint = GroupedListColors.Yellow,
                        onClick = { onClickSettings(SettingsScreen.Destination.Tracking) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.browse),
                        icon = Icons.Outlined.Explore,
                        tint = GroupedListColors.Purple,
                        onClick = { onClickSettings(SettingsScreen.Destination.Browse) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.label_data_storage),
                        icon = Icons.Outlined.Storage,
                        tint = GroupedListColors.Indigo,
                        onClick = { onClickSettings(SettingsScreen.Destination.DataAndStorage) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_security),
                        icon = Icons.Outlined.Security,
                        tint = GroupedListColors.Blue,
                        onClick = { onClickSettings(SettingsScreen.Destination.Security) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_advanced),
                        icon = Icons.Outlined.Code,
                        tint = GroupedListColors.Gray,
                        showDivider = false,
                        onClick = { onClickSettings(SettingsScreen.Destination.Advanced) },
                    )
                }
            }

            item(key = "activity") {
                GroupedCard {
                    GroupedRow(
                        title = stringResource(KMR.strings.garasu_reading_insights),
                        icon = Icons.Outlined.Insights,
                        tint = GroupedListColors.Pink,
                        onClick = onClickInsights,
                    )
                    val queueSubtitle = when (val queue = downloadQueueStateProvider()) {
                        DownloadQueueState.Stopped -> null
                        is DownloadQueueState.Paused -> stringResource(MR.strings.paused)
                        is DownloadQueueState.Downloading -> pluralStringResource(
                            MR.plurals.download_queue_summary,
                            count = queue.pending,
                            queue.pending,
                        )
                    }
                    GroupedRow(
                        title = stringResource(KMR.strings.garasu_label_downloads),
                        subtitle = queueSubtitle,
                        icon = Icons.Outlined.Download,
                        tint = GroupedListColors.Teal,
                        onClick = onClickDownloads,
                    )
                    if (!showNavUpdates) {
                        GroupedRow(
                            title = stringResource(MR.strings.label_recent_updates),
                            icon = Icons.Outlined.NewReleases,
                            tint = GroupedListColors.Red,
                            onClick = onClickUpdates,
                        )
                    }
                    if (!showNavHistory) {
                        GroupedRow(
                            title = stringResource(MR.strings.label_recent_manga),
                            icon = Icons.Outlined.History,
                            tint = GroupedListColors.Orange,
                            onClick = onClickHistory,
                        )
                    }
                    GroupedRow(
                        title = stringResource(MR.strings.label_stats),
                        icon = Icons.Outlined.QueryStats,
                        tint = GroupedListColors.Purple,
                        onClick = onClickStats,
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.categories),
                        icon = Icons.AutoMirrored.Outlined.Label,
                        tint = GroupedListColors.Orange,
                        onClick = onClickCategories,
                    )
                    GroupedRow(
                        title = stringResource(KMR.strings.option_label_library_update_errors),
                        icon = Icons.Outlined.ErrorOutline,
                        tint = GroupedListColors.Red,
                        showDivider = false,
                        onClick = onClickLibraryUpdateErrors,
                    )
                }
            }

            item(key = "app") {
                GroupedCard {
                    GroupedRow(
                        title = stringResource(MR.strings.label_settings),
                        icon = Icons.Outlined.Settings,
                        tint = GroupedListColors.Gray,
                        onClick = { onClickSettings(null) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.label_help),
                        icon = Icons.AutoMirrored.Outlined.HelpOutline,
                        tint = GroupedListColors.Green,
                        onClick = { uriHandler.openUri(Constants.URL_HELP) },
                    )
                    GroupedRow(
                        title = stringResource(MR.strings.pref_category_about),
                        icon = Icons.Outlined.Info,
                        tint = GroupedListColors.Gray,
                        showDivider = false,
                        onClick = { onClickSettings(SettingsScreen.Destination.About) },
                    )
                }
            }
        }
    }
}
// KMK <--
