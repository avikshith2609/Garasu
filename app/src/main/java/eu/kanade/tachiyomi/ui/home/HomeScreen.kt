package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFilter
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import eu.kanade.core.preference.asState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.download.DownloadsTab
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.glass.GlassTabBar
import tachiyomi.presentation.core.glass.GlassTabBarDefaults
import tachiyomi.presentation.core.glass.GlassTabBarItem
import tachiyomi.presentation.core.glass.GlassTabRail
import tachiyomi.presentation.core.glass.LocalFloatingBarInset
import tachiyomi.presentation.core.glass.LocalFloatingRailInset
import tachiyomi.presentation.core.glass.LocalGlassBackdrop
import tachiyomi.presentation.core.glass.glassSource
import tachiyomi.presentation.core.glass.rememberLayerBackdrop
import tachiyomi.presentation.core.i18n.pluralStringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object HomeScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = HomeScreen

    private val librarySearchEvent = Channel<String>()
    private val openTabEvent = Channel<Tab>()
    private val showBottomNavEvent = Channel<Boolean>()

    @Suppress("ConstPropertyName")
    private const val TabFadeDuration = 200

    @Suppress("ConstPropertyName")
    private const val TabNavigatorKey = "HomeTabs"

    private val TABS = listOf(
        LibraryTab,
        UpdatesTab,
        HistoryTab,
        // KMK -->
        // Garasu: the order of Tachimanga's tabs
        DownloadsTab,
        // KMK <--
        BrowseTab,
        MoreTab,
    )

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow

        // SY -->
        val scope = rememberCoroutineScope()
        val alwaysShowLabel by remember {
            Injekt.get<UiPreferences>().bottomBarLabels.asState(scope)
        }
        // SY <--

        TabNavigator(
            tab = LibraryTab,
            key = TabNavigatorKey,
        ) { tabNavigator ->
            // Provide usable navigator to content screen
            CompositionLocalProvider(LocalNavigator provides navigator) {
                // KMK -->
                // Garasu: the tabs float over the screen on a capsule of Liquid Glass, at the bottom on
                // phones and at the right-hand side on tablets
                val bottomNavVisible by produceState(initialValue = true) {
                    showBottomNavEvent.receiveAsFlow().collectLatest { value = it }
                }
                val backdrop = rememberLayerBackdrop()
                val tabs = TABS.fastFilter { it.isEnabled() }
                val sideRail = isTabletUi()
                val barInset = if (bottomNavVisible && !sideRail) GlassTabBarDefaults.ContentInset else 0.dp
                val railInset = if (bottomNavVisible && sideRail) GlassTabBarDefaults.RailContentInset else 0.dp

                Box(modifier = Modifier.fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalFloatingBarInset provides barInset,
                        LocalFloatingRailInset provides railInset,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .glassSource(backdrop),
                        ) {
                            // KMK <--
                            AnimatedContent(
                                targetState = tabNavigator.current,
                                transitionSpec = {
                                    materialFadeThroughIn(initialScale = 1f, durationMillis = TabFadeDuration) togetherWith
                                        materialFadeThroughOut(durationMillis = TabFadeDuration)
                                },
                                label = "tabContent",
                                contentKey = { it.key },
                            ) {
                                tabNavigator.saveableState(key = "currentTab", it) {
                                    it.Content()
                                }
                            }
                            // KMK -->
                        }
                    }

                    AnimatedVisibility(
                        visible = bottomNavVisible,
                        enter = if (sideRail) {
                            slideInHorizontally(initialOffsetX = { it }) + fadeIn()
                        } else {
                            slideInVertically(initialOffsetY = { it }) + fadeIn()
                        },
                        exit = if (sideRail) {
                            slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
                        } else {
                            slideOutVertically(targetOffsetY = { it }) + fadeOut()
                        },
                        modifier = Modifier.align(if (sideRail) Alignment.CenterEnd else Alignment.BottomCenter),
                    ) {
                        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
                            FloatingTabBar(tabs = tabs, alwaysShowLabel = alwaysShowLabel, sideRail = sideRail)
                        }
                    }
                }
                // KMK <--
            }

            val goToLibraryTab = { tabNavigator.current = LibraryTab }

            BackHandler(enabled = tabNavigator.current != LibraryTab, onBack = goToLibraryTab)

            LaunchedEffect(Unit) {
                launch {
                    librarySearchEvent.receiveAsFlow().collectLatest {
                        goToLibraryTab()
                        LibraryTab.search(it)
                    }
                }
                launch {
                    openTabEvent.receiveAsFlow().collectLatest {
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            Tab.Updates -> UpdatesTab
                            Tab.History -> HistoryTab
                            is Tab.Browse -> {
                                if (it.toExtensions) {
                                    BrowseTab.showExtension()
                                }
                                BrowseTab
                            }
                            // KMK -->
                            is Tab.More -> if (it.toDownloads) DownloadsTab else MoreTab
                            // KMK <--
                        }

                        if (it is Tab.Library && it.mangaIdToOpen != null) {
                            navigator.push(MangaScreen(it.mangaIdToOpen))
                        }
                        if (it is Tab.More) {
                            // KMK -->
                            if (it.toDownloads) {
                                DownloadsTab.showQueue()
                            } else if (it.toLibraryUpdateErrors) {
                                navigator.push(LibraryUpdateErrorScreen())
                            } else if (it.toMangadexSettings) {
                                navigator.push(SettingsScreen(SettingsScreen.Destination.Mangadex))
                                // KMK <--
                            }
                        }
                    }
                }
            }
        }
    }

    // KMK -->
    @Composable
    private fun FloatingTabBar(
        tabs: List<eu.kanade.presentation.util.Tab>,
        alwaysShowLabel: Boolean,
        sideRail: Boolean,
    ) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selectedIndex = tabs.indexOfFirst { tabNavigator.current::class == it::class }.coerceAtLeast(0)
        val items = tabs.map { tab ->
            GlassTabBarItem(
                key = tab.key,
                label = tab.options.title,
                onClick = {
                    if (tabNavigator.current::class != tab::class) {
                        tabNavigator.current = tab
                    } else {
                        scope.launch { tab.onReselect(navigator) }
                    }
                },
                icon = { NavigationIconItem(tab) },
            )
        }
        if (sideRail) {
            GlassTabRail(
                items = items,
                selectedIndex = selectedIndex,
                showLabels = alwaysShowLabel,
                modifier = Modifier
                    .windowInsetsPadding(
                        WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.End + WindowInsetsSides.Vertical),
                    )
                    .padding(end = GlassTabBarDefaults.RailMargin),
            )
            return
        }
        GlassTabBar(
            items = items,
            selectedIndex = selectedIndex,
            showLabels = alwaysShowLabel,
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                )
                .padding(
                    start = GlassTabBarDefaults.HorizontalMargin,
                    end = GlassTabBarDefaults.HorizontalMargin,
                    bottom = GlassTabBarDefaults.BottomMargin,
                )
                .widthIn(max = GlassTabBarDefaults.MaxWidth),
        )
    }
    // KMK <--

    @Composable
    private fun NavigationIconItem(tab: eu.kanade.presentation.util.Tab) {
        BadgedBox(
            badge = {
                when {
                    tab is UpdatesTab -> {
                        val count by produceState(initialValue = 0) {
                            val pref = Injekt.get<LibraryPreferences>()
                            combine(
                                pref.newShowUpdatesCount.changes(),
                                pref.newUpdatesCount.changes(),
                            ) { show, count -> if (show) count else 0 }
                                .collectLatest { value = it }
                        }
                        if (count > 0) {
                            Badge {
                                val desc = pluralStringResource(
                                    MR.plurals.notification_chapters_generic,
                                    count = count,
                                    count,
                                )
                                Text(
                                    text = count.toString(),
                                    modifier = Modifier.semantics { contentDescription = desc },
                                )
                            }
                        }
                    }
                    // KMK -->
                    tab is DownloadsTab -> {
                        val count by produceState(initialValue = 0) {
                            Injekt.get<DownloadManager>().queueState
                                .collectLatest { value = it.size }
                        }
                        if (count > 0) {
                            Badge {
                                Text(text = count.toString())
                            }
                        }
                    }
                    // KMK <--
                    BrowseTab::class.isInstance(tab) -> {
                        val count by produceState(initialValue = 0) {
                            Injekt.get<SourcePreferences>().extensionUpdatesCount.changes()
                                .collectLatest { value = it }
                        }
                        if (count > 0) {
                            Badge {
                                val desc = pluralStringResource(
                                    MR.plurals.update_check_notification_ext_updates,
                                    count = count,
                                    count,
                                )
                                Text(
                                    text = count.toString(),
                                    modifier = Modifier.semantics { contentDescription = desc },
                                )
                            }
                        }
                    }
                }
            },
        ) {
            Icon(
                painter = tab.options.icon!!,
                contentDescription = tab.options.title,
            )
        }
    }

    suspend fun search(query: String) {
        librarySearchEvent.send(query)
    }

    suspend fun openTab(tab: Tab) {
        openTabEvent.send(tab)
    }

    suspend fun showBottomNav(show: Boolean) {
        showBottomNavEvent.send(show)
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
        data class More(
            val toDownloads: Boolean,
            // KMK -->
            val toLibraryUpdateErrors: Boolean = false,
            val toMangadexSettings: Boolean = false,
            // KMK <--
        ) : Tab
    }
}
