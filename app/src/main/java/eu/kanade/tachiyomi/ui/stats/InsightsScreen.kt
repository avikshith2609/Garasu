package eu.kanade.tachiyomi.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.GroupedCard
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.glass.GlassSegmentedControl
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// KMK -->
/** Garasu's Reading insights (More → Reading insights). */
class InsightsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { InsightsScreenModel() }
        val state by screenModel.state.collectAsState()

        val ranges = InsightsScreenModel.Range.entries
        val rangeLabels = listOf(
            stringResource(KMR.strings.garasu_range_7_days),
            stringResource(KMR.strings.garasu_range_30_days),
            stringResource(KMR.strings.garasu_range_this_year),
            stringResource(KMR.strings.garasu_range_all_time),
        )

        Scaffold(
            topBar = { scrollBehavior ->
                Column {
                    AppBar(
                        title = stringResource(KMR.strings.garasu_reading_insights),
                        navigateUp = navigator::pop,
                        scrollBehavior = scrollBehavior,
                    )
                    if (state.hasActivity) {
                        GlassSegmentedControl(
                            options = rangeLabels,
                            selectedIndex = ranges.indexOf(state.range),
                            onSelect = { screenModel.setRange(ranges[it]) },
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .widthIn(max = 460.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            },
        ) { contentPadding ->
            when {
                state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
                !state.hasActivity -> EmptyScreen(
                    stringRes = KMR.strings.garasu_insights_empty,
                    modifier = Modifier.padding(contentPadding),
                )
                else -> InsightsContent(
                    state = state,
                    contentPadding = contentPadding,
                    onClickManga = { navigator.push(MangaScreen(it)) },
                )
            }
        }
    }
}

@Composable
private fun InsightsContent(
    state: InsightsScreenModel.State,
    contentPadding: PaddingValues,
    onClickManga: (Long) -> Unit,
) {
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item(key = "time") {
            GroupedCard(header = stringResource(KMR.strings.garasu_reading_time)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = formatDuration(state.readingMillis),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (state.rangeStart != null && state.rangeEnd != null) {
                        Text(
                            text = "${state.rangeStart.format(dateFormat)} – ${state.rangeEnd.format(dateFormat)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    BarChart(bars = state.bars)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(
                            when (state.range) {
                                InsightsScreenModel.Range.Week, InsightsScreenModel.Range.Month ->
                                    KMR.strings.garasu_daily_totals
                                InsightsScreenModel.Range.Year -> KMR.strings.garasu_monthly_totals
                                InsightsScreenModel.Range.AllTime -> KMR.strings.garasu_yearly_totals
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = stringResource(KMR.strings.garasu_insights_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 4.dp),
            )
        }

        item(key = "streaks") {
            StatTiles(
                header = stringResource(KMR.strings.garasu_reading_streaks),
                tiles = listOf(
                    stringResource(KMR.strings.garasu_current_streak) to state.currentStreak.toString(),
                    stringResource(KMR.strings.garasu_longest_streak) to state.longestStreak.toString(),
                ),
                unit = stringResource(KMR.strings.garasu_days),
            )
        }

        item(key = "totals") {
            StatTiles(
                header = stringResource(KMR.strings.garasu_reading_totals),
                tiles = listOf(
                    stringResource(KMR.strings.garasu_reading_days) to state.readingDays.toString(),
                    stringResource(KMR.strings.garasu_titles_read) to state.titlesRead.toString(),
                    stringResource(KMR.strings.garasu_chapters_read) to state.chaptersRead.toString(),
                ),
            )
        }

        item(key = "activity") {
            GroupedCard(
                header = stringResource(KMR.strings.garasu_reading_activity),
                trailingHeader = stringResource(KMR.strings.garasu_last_12_weeks),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Heatmap(levels = state.heatmap)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(KMR.strings.garasu_less),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        (0..4).forEach { level ->
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 2.dp)
                                    .size(10.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .then(Modifier.heatColor(level)),
                            )
                        }
                        Text(
                            text = stringResource(KMR.strings.garasu_more),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (state.topSeries.isNotEmpty()) {
            item(key = "top") {
                val maxMillis = state.topSeries.maxOf { it.millis }.coerceAtLeast(1L)
                GroupedCard(header = stringResource(KMR.strings.garasu_most_read)) {
                    state.topSeries.forEach { series ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onClickManga(series.manga.id) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MangaCover.Book(
                                data = series.manga.asMangaCover(),
                                modifier = Modifier.width(44.dp),
                                shape = RoundedCornerShape(6.dp),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = series.manga.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = formatDuration(series.millis),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                                series.manga.author?.takeIf { it.isNotBlank() }?.let {
                                    Text(
                                        text = it,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { series.millis.toFloat() / maxMillis },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp)
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    drawStopIndicator = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "library") {
            StatTiles(
                header = stringResource(KMR.strings.garasu_library_overview),
                tiles = listOf(
                    stringResource(KMR.strings.garasu_in_library) to state.overview.inLibrary.toString(),
                    stringResource(KMR.strings.garasu_started) to state.overview.started.toString(),
                    stringResource(KMR.strings.garasu_completed) to state.overview.completed.toString(),
                ),
            )
        }
    }
}

/** A row of tiles with a big number and a small label, as Tachimanga's streaks and totals. */
@Composable
private fun StatTiles(
    header: String,
    tiles: List<Pair<String, String>>,
    unit: String? = null,
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            text = header,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            tiles.forEach { (label, value) ->
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = value,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (unit != null) {
                            Text(
                                text = unit,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BarChart(bars: List<InsightsScreenModel.Bar>) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val max = bars.maxOfOrNull { it.millis }?.coerceAtLeast(1L) ?: 1L
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(120.dp),
    ) {
        if (bars.isEmpty()) return@Canvas
        val slot = size.width / bars.size
        val barWidth = (slot * 0.62f).coerceAtMost(28.dp.toPx())
        val radius = CornerRadius(minOf(barWidth / 2f, 4.dp.toPx()))
        bars.forEachIndexed { index, bar ->
            val left = index * slot + (slot - barWidth) / 2f
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, 0f),
                size = Size(barWidth, size.height),
                cornerRadius = radius,
            )
            if (bar.millis > 0L) {
                val height = (bar.millis.toFloat() / max * size.height).coerceAtLeast(2.dp.toPx())
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(left, size.height - height),
                    size = Size(barWidth, height),
                    cornerRadius = radius,
                )
            }
        }
    }
    if (bars.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(
                text = bars.first().label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (bars.size > 2) {
                Text(
                    text = bars[bars.size / 2].label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = bars.last().label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun Modifier.heatColor(level: Int): Modifier {
    val primary = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val color = when (level) {
        0 -> empty
        1 -> primary.copy(alpha = 0.3f)
        2 -> primary.copy(alpha = 0.55f)
        3 -> primary.copy(alpha = 0.8f)
        else -> primary
    }
    return this.background(color)
}

@Composable
private fun Heatmap(levels: List<Int>) {
    val primary = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(12f / 7f),
    ) {
        val columns = 12
        val rows = 7
        val gap = 3.dp.toPx()
        val cell = minOf((size.width - gap * (columns - 1)) / columns, (size.height - gap * (rows - 1)) / rows)
        val radius = CornerRadius(3.dp.toPx())
        levels.forEachIndexed { index, level ->
            if (level < 0) return@forEachIndexed
            val column = index / rows
            val row = index % rows
            val color = when (level) {
                0 -> empty
                1 -> primary.copy(alpha = 0.3f)
                2 -> primary.copy(alpha = 0.55f)
                3 -> primary.copy(alpha = 0.8f)
                else -> primary
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(column * (cell + gap), row * (cell + gap)),
                size = Size(cell, cell),
                cornerRadius = radius,
            )
        }
    }
}

private fun formatDuration(millis: Long): String {
    val totalMinutes = millis / 60_000L
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}
// KMK <--
