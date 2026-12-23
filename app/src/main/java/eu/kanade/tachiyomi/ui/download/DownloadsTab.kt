package eu.kanade.tachiyomi.ui.download

import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.GarasuUpscaledBadge
import eu.kanade.presentation.components.NestedMenuItem
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.theme.colorscheme.AndroidViewColorScheme
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.databinding.DownloadListBinding
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.util.upscale.GarasuPageUpscaler
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassExtendedFab
import tachiyomi.presentation.core.glass.GlassSegmentedControl
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import kotlin.math.roundToInt

// KMK -->
/**
 * Garasu's Downloads tab, as in Tachimanga: the download queue, and what's already on the device
 * (by title, with how many chapters and how much room they take, to open or delete).
 */
data object DownloadsTab : Tab {
    @Suppress("unused")
    private fun readResolve(): Any = DownloadsTab

    private const val PAGE_QUEUE = 0
    private const val PAGE_ON_DEVICE = 1

    private val requestedPage = MutableStateFlow<Int?>(null)

    /** Opens the tab on the queue (from the download notification). */
    fun showQueue() {
        requestedPage.value = PAGE_QUEUE
    }

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 5u,
            title = stringResource(KMR.strings.garasu_label_downloads),
            icon = rememberVectorPainter(Icons.Outlined.Download),
        )

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val queueModel = rememberScreenModel { DownloadQueueScreenModel(navigator = navigator) }
        val deviceModel = rememberScreenModel { DownloadedMangaScreenModel() }
        val downloadList by queueModel.state.collectAsState()
        val deviceState by deviceModel.state.collectAsState()
        val downloadCount by remember { derivedStateOf { downloadList.sumOf { it.subItems.size } } }

        var page by rememberSaveable {
            mutableStateOf(if (downloadList.isEmpty()) PAGE_ON_DEVICE else PAGE_QUEUE)
        }
        LaunchedEffect(Unit) {
            requestedPage.collect {
                if (it != null) {
                    page = it
                    requestedPage.value = null
                }
            }
        }

        var fabExpanded by remember { mutableStateOf(true) }
        val fabConnection = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    fabExpanded = available.y >= 0
                    return Offset.Zero
                }
            }
        }

        val queueLabel = stringResource(KMR.strings.garasu_downloads_queue)
        val segments = listOf(
            if (downloadCount > 0) "$queueLabel · $downloadCount" else queueLabel,
            stringResource(KMR.strings.garasu_downloads_on_device),
        )

        Scaffold(
            topBar = { scrollBehavior ->
                Column {
                    AppBar(
                        title = stringResource(KMR.strings.garasu_label_downloads),
                        actions = {
                            if (page == PAGE_QUEUE && downloadList.isNotEmpty()) {
                                QueueActions(queueModel)
                            }
                        },
                        scrollBehavior = scrollBehavior,
                    )
                    GlassSegmentedControl(
                        options = segments,
                        selectedIndex = page,
                        onSelect = { page = it },
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = 380.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            },
            floatingActionButton = {
                if (page == PAGE_QUEUE) {
                    val isRunning by queueModel.isDownloaderRunning.collectAsState()
                    // KMK -->
                    // Garasu: a capsule of glass (was SmallExtendedFloatingActionButton)
                    GlassExtendedFab(
                        // KMK <--
                        text = {
                            Text(text = stringResource(if (isRunning) MR.strings.action_pause else MR.strings.action_resume))
                        },
                        icon = {
                            Icon(
                                imageVector = if (isRunning) Icons.Outlined.Pause else Icons.Filled.PlayArrow,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            if (isRunning) queueModel.pauseDownloads() else queueModel.startDownloads()
                        },
                        expanded = fabExpanded,
                        modifier = Modifier.animateFloatingActionButton(
                            visible = downloadList.isNotEmpty(),
                            alignment = Alignment.BottomEnd,
                        ),
                    )
                }
            },
        ) { contentPadding ->
            Box(modifier = Modifier.nestedScroll(fabConnection)) {
                when (page) {
                    PAGE_QUEUE -> QueueList(
                        screenModel = queueModel,
                        downloadList = downloadList,
                        contentPadding = contentPadding,
                    )
                    else -> OnDeviceList(
                        state = deviceState,
                        contentPadding = contentPadding,
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onClickDelete = deviceModel::requestDelete,
                    )
                }
            }
        }

        deviceState.deleting?.let { manga ->
            AlertDialog(
                onDismissRequest = { deviceModel.requestDelete(null) },
                title = { Text(text = manga.title) },
                text = { Text(text = stringResource(MR.strings.delete_downloads_for_manga)) },
                confirmButton = {
                    TextButton(onClick = { deviceModel.delete(manga) }) {
                        Text(text = stringResource(MR.strings.action_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deviceModel.requestDelete(null) }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }

    @Composable
    private fun QueueActions(screenModel: DownloadQueueScreenModel) {
        var sortExpanded by remember { mutableStateOf(false) }
        val onDismissRequest = { sortExpanded = false }
        DropdownMenu(
            expanded = sortExpanded,
            onDismissRequest = onDismissRequest,
        ) {
            NestedMenuItem(
                text = { Text(text = stringResource(MR.strings.action_order_by_upload_date)) },
                children = { closeMenu ->
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_newest)) },
                        onClick = {
                            screenModel.reorderQueue({ it.download.chapter.dateUpload }, true)
                            closeMenu()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_oldest)) },
                        onClick = {
                            screenModel.reorderQueue({ it.download.chapter.dateUpload }, false)
                            closeMenu()
                        },
                    )
                },
            )
            NestedMenuItem(
                text = { Text(text = stringResource(MR.strings.action_order_by_chapter_number)) },
                children = { closeMenu ->
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_asc)) },
                        onClick = {
                            screenModel.reorderQueue({ it.download.chapter.chapterNumber }, false)
                            closeMenu()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_desc)) },
                        onClick = {
                            screenModel.reorderQueue({ it.download.chapter.chapterNumber }, true)
                            closeMenu()
                        },
                    )
                },
            )
        }

        AppBarActions(
            persistentListOf(
                AppBar.Action(
                    title = stringResource(MR.strings.action_sort),
                    icon = Icons.AutoMirrored.Outlined.Sort,
                    onClick = { sortExpanded = true },
                ),
                AppBar.OverflowAction(
                    title = stringResource(MR.strings.action_cancel_all),
                    onClick = { screenModel.clearQueue() },
                ),
            ),
        )
    }

    @Composable
    private fun QueueList(
        screenModel: DownloadQueueScreenModel,
        downloadList: List<DownloadHeaderItem>,
        contentPadding: PaddingValues,
    ) {
        if (downloadList.isEmpty()) {
            EmptyScreen(
                stringRes = MR.strings.information_no_downloads,
                modifier = Modifier.padding(contentPadding),
            )
            return
        }

        // Its own scope, so the collectors below stop when the list leaves (switching segments)
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        // Garasu: a line above the list while upscaling is slowed for the device's heat
        val cooling by GarasuPageUpscaler.cooling.collectAsState()
        val coolingSpace = if (cooling != null) 32.dp else 0.dp
        val appContext = LocalContext.current.applicationContext
        // (kept up to date also while no page asks how hot it is)
        LaunchedEffect(cooling != null) {
            while (cooling != null) {
                delay(5_000)
                GarasuPageUpscaler.heat(appContext)
            }
        }
        val left = with(density) { contentPadding.calculateLeftPadding(layoutDirection).toPx().roundToInt() }
        val top = with(density) { (contentPadding.calculateTopPadding() + coolingSpace).toPx().roundToInt() }
        val right = with(density) { contentPadding.calculateRightPadding(layoutDirection).toPx().roundToInt() }
        val bottom = with(density) { contentPadding.calculateBottomPadding().toPx().roundToInt() }
        val colorScheme = AndroidViewColorScheme(MaterialTheme.colorScheme)

        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    screenModel.controllerBinding = DownloadListBinding.inflate(LayoutInflater.from(context))
                    screenModel.adapter = DownloadAdapter(screenModel.listener, colorScheme)
                    screenModel.controllerBinding.root.adapter = screenModel.adapter
                    screenModel.adapter?.isHandleDragEnabled = true
                    screenModel.controllerBinding.root.layoutManager = LinearLayoutManager(context)
                    screenModel.controllerBinding.root.clipToPadding = false

                    ViewCompat.setNestedScrollingEnabled(screenModel.controllerBinding.root, true)

                    scope.launchUI {
                        screenModel.getDownloadStatusFlow().collect(screenModel::onStatusChange)
                    }
                    scope.launchUI {
                        screenModel.getDownloadProgressFlow().collect(screenModel::onUpdateDownloadedPages)
                    }

                    screenModel.controllerBinding.root
                },
                update = {
                    screenModel.controllerBinding.root.updatePadding(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                    )
                    screenModel.adapter?.updateDataSet(downloadList)
                },
            )
            cooling?.let {
                Text(
                    text = stringResource(
                        if (it.stopped) {
                            KMR.strings.garasu_downloads_cooling_stopped
                        } else {
                            KMR.strings.garasu_downloads_cooling
                        },
                        it.percent,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = contentPadding.calculateTopPadding() + 6.dp),
                )
            }
        }
    }

    @Composable
    private fun OnDeviceList(
        state: DownloadedMangaScreenModel.State,
        contentPadding: PaddingValues,
        onClickManga: (Long) -> Unit,
        onClickDelete: (tachiyomi.domain.manga.model.Manga) -> Unit,
    ) {
        when {
            state.isLoading -> {
                LoadingScreen(Modifier.padding(contentPadding))
                return
            }
            state.items.isEmpty() -> {
                EmptyScreen(
                    stringRes = KMR.strings.garasu_downloads_nothing_on_device,
                    modifier = Modifier.padding(contentPadding),
                )
                return
            }
        }

        val context = LocalContext.current
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "summary") {
                GlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    style = GlassDefaults.frosted(),
                    cornerRadius = 20.dp,
                    backdrop = null,
                ) {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(
                            text = Formatter.formatShortFileSize(context, state.totalBytes),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(
                                KMR.strings.garasu_downloads_summary,
                                pluralStringResource(
                                    MR.plurals.manga_num_chapters,
                                    count = state.totalChapters,
                                    state.totalChapters,
                                ),
                                state.items.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(items = state.items, key = { it.manga.id }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onClickManga(item.manga.id) }
                        .height(88.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    MangaCover.Book(
                        data = item.manga.asMangaCover(),
                        modifier = Modifier.fillMaxHeight(),
                        shape = MaterialTheme.shapes.small,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.manga.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Garasu: files that aren't one of its chapters are counted apart
                        val others = item.otherName?.let {
                            stringResource(KMR.strings.garasu_downloads_unmatched_file, it)
                        } ?: item.otherCount.takeIf { it > 0 }?.let {
                            pluralStringResource(
                                if (item.chapterCount > 0) {
                                    KMR.plurals.garasu_downloads_other_files
                                } else {
                                    KMR.plurals.garasu_downloads_unmatched_files
                                },
                                count = it,
                                it,
                            )
                        }
                        val chapters = listOfNotNull(
                            item.chapterCount.takeIf { it > 0 || others == null }?.let {
                                pluralStringResource(MR.plurals.manga_num_chapters, count = it, it)
                            },
                            others,
                        ).joinToString(" · ")
                        Row(
                            modifier = Modifier.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = item.sizeBytes
                                    ?.let { "$chapters · ${Formatter.formatShortFileSize(context, it)}" }
                                    ?: chapters,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            // Garasu: whether its chapters are upscaled (all of them, or how many)
                            if (item.upscaledCount > 0) {
                                GarasuUpscaledBadge(
                                    text = if (item.upscaledCount >= item.chapterCount) {
                                        stringResource(KMR.strings.garasu_upscale_badge_upscaled)
                                    } else {
                                        stringResource(
                                            KMR.strings.garasu_downloads_upscaled_some,
                                            item.upscaledCount,
                                            item.chapterCount,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onClickDelete(item.manga) }) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(MR.strings.action_delete),
                        )
                    }
                }
            }
        }
    }
}
// KMK <--
