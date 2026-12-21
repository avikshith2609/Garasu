package eu.kanade.presentation.more.settings.screen

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.fastMap
import androidx.core.net.toUri
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TriStateListDialog
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.upscale.GarasuBackgroundStats
import eu.kanade.tachiyomi.util.upscale.GarasuChapterUpscaler
import eu.kanade.tachiyomi.util.upscale.GarasuNpu
import eu.kanade.tachiyomi.util.upscale.GarasuPageUpscaler
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date
import java.util.Locale

object SettingsDownloadScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsDownloadScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_downloads

    @Composable
    override fun getPreferences(): List<Preference> {
        val getCategories = remember { Injekt.get<GetCategories>() }
        val allCategories by getCategories.subscribe().collectAsState(initial = emptyList())

        val downloadPreferences = remember { Injekt.get<DownloadPreferences>() }
        val parallelSourceLimit by downloadPreferences.parallelSourceLimit.collectAsState()
        val parallelPageLimit by downloadPreferences.parallelPageLimit.collectAsState()
        // KMK -->
        val parallelChapterLimit by downloadPreferences.garasuParallelChapterLimit.collectAsState()
        // KMK <--
        return listOf(
            Preference.PreferenceItem.SwitchPreference(
                preference = downloadPreferences.downloadOnlyOverWifi,
                title = stringResource(MR.strings.connected_to_wifi),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = downloadPreferences.saveChaptersAsCBZ,
                title = stringResource(MR.strings.save_chapter_as_cbz),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = downloadPreferences.splitTallImages,
                title = stringResource(MR.strings.split_tall_images),
                subtitle = stringResource(MR.strings.split_tall_images_summary),
            ),
            Preference.PreferenceItem.SliderPreference(
                value = parallelSourceLimit,
                valueRange = 1..10,
                title = stringResource(MR.strings.pref_download_concurrent_sources),
                onValueChanged = { downloadPreferences.parallelSourceLimit.set(it) },
            ),
            // KMK -->
            Preference.PreferenceItem.SliderPreference(
                value = parallelChapterLimit,
                valueRange = 1..5,
                title = stringResource(KMR.strings.garasu_download_concurrent_chapters),
                subtitle = stringResource(KMR.strings.garasu_download_concurrent_chapters_summary),
                onValueChanged = { downloadPreferences.garasuParallelChapterLimit.set(it) },
            ),
            // KMK <--
            Preference.PreferenceItem.SliderPreference(
                value = parallelPageLimit,
                valueRange = 1..15,
                title = stringResource(MR.strings.pref_download_concurrent_pages),
                subtitle = stringResource(MR.strings.pref_download_concurrent_pages_summary),
                onValueChanged = { downloadPreferences.parallelPageLimit.set(it) },
            ),
            getDeleteChaptersGroup(
                downloadPreferences = downloadPreferences,
                categories = allCategories,
            ),
            getAutoDownloadGroup(
                downloadPreferences = downloadPreferences,
                allCategories = allCategories,
            ),
            getDownloadAheadGroup(downloadPreferences = downloadPreferences),
            // KMK -->
            getDownloadCacheRenewInterval(downloadPreferences = downloadPreferences),
            getGarasuUpscaleGroup(),
            // KMK <--
        )
    }

    // KMK -->
    /** Garasu: upscaling every downloaded chapter, its switch and what it's doing. */
    @Composable
    private fun getGarasuUpscaleGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val readerPreferences = remember { Injekt.get<ReaderPreferences>() }
        val enabled by readerPreferences.garasuUpscaleDownloads.collectAsState()
        val status by GarasuChapterUpscaler.status.collectAsState()
        val gpuFallback by readerPreferences.garasuUpscaleGpuFallback.collectAsState()
        val available = remember(gpuFallback) { GarasuPageUpscaler.isAvailable(context) }
        val gpuPossible = remember { GarasuPageUpscaler.canUseGpu(context) }
        val gpuToo by readerPreferences.garasuUpscaleGpuToo.collectAsState()
        val gpuTooPossible = remember(gpuFallback) { GarasuPageUpscaler.canUseGpuToo(context) }
        val gpuTooCrashed = remember(gpuToo) { GarasuPageUpscaler.gpuTooCrashed(context) }
        val twoAtOnce = remember(status) { GarasuPageUpscaler.twoAtOnceState(context) }
        // Outside the app: how fast, whether Android stopped the work, and battery optimisation
        val backgroundChanges by GarasuBackgroundStats.changes.collectAsState()
        var batteryChecks by remember { mutableIntStateOf(0) }
        val optimized = remember(batteryChecks, status) {
            !context.powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }
        val outside = garasuOutsideTheApp(backgroundChanges, optimized)
        val runsOn = remember(gpuFallback, status) { GarasuPageUpscaler.currentAccelerator(context) }
        val finished = remember(status) { GarasuChapterUpscaler.finishedCount() }
        val olderUpscales by GarasuChapterUpscaler.olderUpscales.collectAsState()
        val olderCount = pluralStringResource(
            KMR.plurals.garasu_upscale_older_count,
            count = olderUpscales.size,
            olderUpscales.size,
        )
        val scope = rememberCoroutineScope()
        var confirmRedownload by remember { mutableStateOf(false) }
        if (confirmRedownload) {
            AlertDialog(
                onDismissRequest = { confirmRedownload = false },
                title = { Text(text = stringResource(KMR.strings.garasu_upscale_older_confirm_title)) },
                text = { Text(text = stringResource(KMR.strings.garasu_upscale_older_confirm, olderCount)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmRedownload = false
                            scope.launch {
                                val queued = GarasuChapterUpscaler.redownloadOlder()
                                context.toast(
                                    context.stringResource(
                                        KMR.strings.garasu_upscale_older_queued,
                                        context.pluralStringResource(
                                            KMR.plurals.garasu_upscale_older_count,
                                            queued,
                                            queued,
                                        ),
                                    ),
                                )
                            }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRedownload = false }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        val paused = when (status.paused) {
            GarasuChapterUpscaler.Pause.Scrolling -> stringResource(KMR.strings.garasu_upscale_paused_scrolling)
            GarasuChapterUpscaler.Pause.Heat -> stringResource(KMR.strings.garasu_upscale_paused_heat)
            null -> null
        }
        val statusText = when {
            !available -> stringResource(KMR.strings.garasu_upscale_test_unavailable)
            status.unsupported || GarasuChapterUpscaler.isUnsupported() || GarasuPageUpscaler.isBroken(context) ->
                stringResource(KMR.strings.garasu_upscale_status_unsupported)
            !enabled -> stringResource(KMR.strings.garasu_upscale_status_done, finished)
            status.running && status.chapter != null -> listOfNotNull(
                stringResource(
                    KMR.strings.garasu_upscale_status_working,
                    status.manga.orEmpty(),
                    status.chapter.orEmpty(),
                    status.page,
                    status.pages,
                ),
                paused,
            ).joinToString("\n")
            status.waitingForReader -> stringResource(KMR.strings.garasu_upscale_notification_waiting)
            status.running -> stringResource(KMR.strings.garasu_upscale_notification_looking)
            else -> stringResource(KMR.strings.garasu_upscale_status_done, finished)
        }

        return Preference.PreferenceGroup(
            title = stringResource(KMR.strings.garasu_upscale_group),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.garasuUpscaleDownloads,
                    title = stringResource(KMR.strings.garasu_upscale_downloads),
                    subtitle = stringResource(KMR.strings.garasu_upscale_downloads_summary),
                    enabled = available,
                    onValueChanged = { on ->
                        readerPreferences.garasuUpscaleDownloads.set(on)
                        if (on) GarasuChapterUpscaler.onEnabled()
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.garasuUpscaleMixed,
                    title = stringResource(KMR.strings.garasu_upscale_mixed),
                    subtitle = stringResource(KMR.strings.garasu_upscale_mixed_summary),
                    enabled = available,
                ),
                // The JPEG quality upscaled pages are saved at (the Upscale test measures each)
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.garasuUpscaleQuality,
                    entries = GarasuPageUpscaler.QUALITIES.associateWith { it.toString() }.toImmutableMap(),
                    title = stringResource(KMR.strings.garasu_upscale_quality),
                    subtitleProvider = { value, _ ->
                        stringResource(KMR.strings.garasu_upscale_quality_summary, value)
                    },
                    enabled = available,
                ),
                // Downloads: the GPU beside the NPU, and two pages at once on the NPU (as the Upscale test found)
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.garasuUpscaleGpuToo,
                    title = stringResource(KMR.strings.garasu_upscale_gpu_too),
                    subtitle = if (gpuTooCrashed && !gpuToo) {
                        stringResource(KMR.strings.garasu_upscale_gpu_too_crashed)
                    } else {
                        stringResource(KMR.strings.garasu_upscale_gpu_too_summary)
                    },
                    enabled = gpuTooPossible,
                    onValueChanged = { on ->
                        if (on) GarasuPageUpscaler.retryGpuToo(context)
                        readerPreferences.garasuUpscaleGpuToo.set(on)
                        true
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.garasu_upscale_two_at_once),
                    subtitle = stringResource(
                        when (twoAtOnce) {
                            GarasuPageUpscaler.TwoAtOnce.Untested -> KMR.strings.garasu_upscale_two_at_once_untested
                            GarasuPageUpscaler.TwoAtOnce.On -> KMR.strings.garasu_upscale_two_at_once_on
                            GarasuPageUpscaler.TwoAtOnce.Off -> KMR.strings.garasu_upscale_two_at_once_off
                            GarasuPageUpscaler.TwoAtOnce.Crashed -> KMR.strings.garasu_upscale_two_at_once_crashed
                        },
                    ),
                    enabled = available,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.garasu_background_title),
                    subtitle = outside,
                    enabled = available,
                    onClick = {
                        // Where battery optimisation is on, it can be turned off from here
                        if (optimized) {
                            try {
                                @SuppressLint("BatteryLife")
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = "package:${context.packageName}".toUri()
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                context.toast(MR.strings.battery_optimization_setting_activity_not_found)
                            }
                        }
                        batteryChecks++
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.garasuUpscaleGpuFallback,
                    title = stringResource(KMR.strings.garasu_upscale_gpu_fallback),
                    subtitle = stringResource(KMR.strings.garasu_upscale_gpu_fallback_summary),
                    enabled = gpuPossible,
                    onValueChanged = { on ->
                        readerPreferences.garasuUpscaleGpuFallback.set(on)
                        // A device the NPU failed on can now be tried again (on the GPU if it fails again)
                        if (on && enabled) GarasuChapterUpscaler.onEnabled()
                        true
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.garasu_upscale_runs_on),
                    subtitle = when (runsOn) {
                        GarasuNpu.Accelerator.Npu -> stringResource(KMR.strings.garasu_upscale_runs_on_npu)
                        GarasuNpu.Accelerator.Gpu -> stringResource(KMR.strings.garasu_upscale_runs_on_gpu)
                        null -> stringResource(KMR.strings.garasu_upscale_runs_on_nothing)
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.garasu_upscale_status),
                    subtitle = statusText,
                ),
                // Chapters an older version upscaled: downloaded again, to be upscaled on the NPU as now
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.garasu_upscale_older),
                    subtitle = stringResource(KMR.strings.garasu_upscale_older_summary, olderCount),
                    enabled = olderUpscales.isNotEmpty() && available,
                    onClick = { confirmRedownload = true },
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(KMR.strings.garasu_upscale_info)),
            ),
        )
    }
    // KMK <--

    @Composable
    private fun getDeleteChaptersGroup(
        downloadPreferences: DownloadPreferences,
        categories: List<Category>,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_delete_chapters),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeAfterMarkedAsRead,
                    title = stringResource(MR.strings.pref_remove_after_marked_as_read),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.removeAfterReadSlots,
                    entries = persistentMapOf(
                        -1 to stringResource(MR.strings.disabled),
                        0 to stringResource(MR.strings.last_read_chapter),
                        1 to stringResource(MR.strings.second_to_last),
                        2 to stringResource(MR.strings.third_to_last),
                        3 to stringResource(MR.strings.fourth_to_last),
                        4 to stringResource(MR.strings.fifth_to_last),
                    ),
                    title = stringResource(MR.strings.pref_remove_after_read),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeBookmarkedChapters,
                    title = stringResource(MR.strings.pref_remove_bookmarked_chapters),
                ),
                getExcludedCategoriesPreference(
                    downloadPreferences = downloadPreferences,
                    categories = { categories },
                ),
            ),
        )
    }

    @Composable
    private fun getExcludedCategoriesPreference(
        downloadPreferences: DownloadPreferences,
        categories: () -> List<Category>,
    ): Preference.PreferenceItem.MultiSelectListPreference {
        return Preference.PreferenceItem.MultiSelectListPreference(
            preference = downloadPreferences.removeExcludeCategories,
            entries = categories()
                .associate { it.id.toString() to it.visualName }
                .toImmutableMap(),
            title = stringResource(MR.strings.pref_remove_exclude_categories),
        )
    }

    @Composable
    private fun getAutoDownloadGroup(
        downloadPreferences: DownloadPreferences,
        allCategories: List<Category>,
    ): Preference.PreferenceGroup {
        val downloadNewChaptersPref = downloadPreferences.downloadNewChapters
        val downloadNewUnreadChaptersOnlyPref = downloadPreferences.downloadNewUnreadChaptersOnly
        val downloadNewChapterCategoriesPref = downloadPreferences.downloadNewChapterCategories
        val downloadNewChapterCategoriesExcludePref = downloadPreferences.downloadNewChapterCategoriesExclude

        val downloadNewChapters by downloadNewChaptersPref.collectAsState()

        val included by downloadNewChapterCategoriesPref.collectAsState()
        val excluded by downloadNewChapterCategoriesExcludePref.collectAsState()
        var showDialog by rememberSaveable { mutableStateOf(false) }
        if (showDialog) {
            TriStateListDialog(
                title = stringResource(MR.strings.categories),
                message = stringResource(MR.strings.pref_download_new_categories_details),
                items = allCategories,
                initialChecked = included.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                initialInversed = excluded.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                itemLabel = { it.visualName },
                onDismissRequest = { showDialog = false },
                onValueChanged = { newIncluded, newExcluded ->
                    downloadNewChapterCategoriesPref.set(newIncluded.fastMap { it.id.toString() }.toSet())
                    downloadNewChapterCategoriesExcludePref.set(newExcluded.fastMap { it.id.toString() }.toSet())
                    showDialog = false
                },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_auto_download),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewChaptersPref,
                    title = stringResource(MR.strings.pref_download_new),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewUnreadChaptersOnlyPref,
                    title = stringResource(MR.strings.pref_download_new_unread_chapters_only),
                    enabled = downloadNewChapters,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.categories),
                    subtitle = getCategoriesLabel(
                        allCategories = allCategories,
                        included = included,
                        excluded = excluded,
                    ),
                    enabled = downloadNewChapters,
                    onClick = { showDialog = true },
                ),
            ),
        )
    }

    @Composable
    private fun getDownloadAheadGroup(
        downloadPreferences: DownloadPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.download_ahead),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.autoDownloadWhileReading,
                    entries = listOf(0, 2, 3, 5, 10)
                        .associateWith {
                            if (it == 0) {
                                stringResource(MR.strings.disabled)
                            } else {
                                pluralStringResource(MR.plurals.next_unread_chapters, count = it, it)
                            }
                        }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.auto_download_while_reading),
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.download_ahead_info)),
            ),
        )
    }

    // KMK -->
    @Composable
    private fun getDownloadCacheRenewInterval(
        downloadPreferences: DownloadPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(KMR.strings.download_cache_renew_interval),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.downloadCacheRenewInterval,
                    entries = persistentMapOf(
                        -1 to stringResource(KMR.strings.download_cache_renew_interval_manual),
                        1 to stringResource(KMR.strings.download_cache_renew_interval_1hour),
                        2 to stringResource(KMR.strings.download_cache_renew_interval_2hour),
                        6 to stringResource(KMR.strings.download_cache_renew_interval_6hour),
                        12 to stringResource(KMR.strings.download_cache_renew_interval_12hour),
                        24 to stringResource(KMR.strings.download_cache_renew_interval_24hour),
                    ),
                    title = stringResource(KMR.strings.download_cache_renew_interval),
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(KMR.strings.download_cache_renew_interval_info)),
            ),
        )
    }
    // KMK <--
}

// KMK -->
/**
 * Garasu: how downloads fare outside the app: how long a download's page takes to upscale with the app open and
 * outside it, the last time Android stopped the work outside the app (in the last day), and a hint to turn battery
 * optimisation off where it's on. [changes] only makes this read again.
 */
@Composable
private fun garasuOutsideTheApp(changes: Long, optimized: Boolean): String {
    val context = LocalContext.current
    val open = remember(changes) { GarasuBackgroundStats.averageMillis(appOpen = true) }
    val away = remember(changes) { GarasuBackgroundStats.averageMillis(appOpen = false) }
    val stop = remember(changes) { GarasuBackgroundStats.lastStop() }
    val seconds = { millis: Long -> String.format(Locale.getDefault(), "%.1f s", millis / 1000.0) }
    val lines = buildList {
        add(
            when {
                open != null && away != null ->
                    stringResource(KMR.strings.garasu_background_speed, seconds(open), seconds(away))
                open != null -> stringResource(KMR.strings.garasu_background_speed_open, seconds(open))
                away != null -> stringResource(KMR.strings.garasu_background_speed_away, seconds(away))
                else -> stringResource(KMR.strings.garasu_background_speed_none)
            },
        )
        if (stop != null) {
            val what = stringResource(
                when (stop.what) {
                    GarasuBackgroundStats.What.Downloads -> KMR.strings.garasu_background_what_downloads
                    GarasuBackgroundStats.What.Upscaling -> KMR.strings.garasu_background_what_upscaling
                },
            )
            val at = DateFormat.getTimeFormat(context).format(Date(stop.at))
            add(
                stringResource(
                    when (stop.why) {
                        GarasuBackgroundStats.Why.TimeLimit -> KMR.strings.garasu_background_stopped_limit
                        GarasuBackgroundStats.Why.Battery -> KMR.strings.garasu_background_stopped_battery
                        GarasuBackgroundStats.Why.NotAllowed -> KMR.strings.garasu_background_stopped_not_allowed
                        GarasuBackgroundStats.Why.Other -> KMR.strings.garasu_background_stopped_other
                    },
                    what,
                    at,
                ),
            )
        }
        if (optimized) add(stringResource(KMR.strings.garasu_background_optimized))
    }
    return lines.joinToString("\n")
}
// KMK <--
