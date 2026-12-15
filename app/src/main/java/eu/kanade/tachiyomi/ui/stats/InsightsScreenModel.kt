package eu.kanade.tachiyomi.ui.stats

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.history.interactor.GetReadingActivity
import tachiyomi.domain.history.model.ReadingActivity
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// KMK -->
/**
 * Garasu's reading insights, as in Tachimanga: reading time over a range, streaks, totals, the last
 * twelve weeks of activity, the most read series and the library at a glance.
 *
 * Reading time is counted on the day each chapter was last read (that's what history keeps).
 */
class InsightsScreenModel(
    private val getReadingActivity: GetReadingActivity = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
) : StateScreenModel<InsightsScreenModel.State>(State()) {

    private val zone: ZoneId = ZoneId.systemDefault()
    private var activity: List<ReadingActivity> = emptyList()
    private val mangaCache = mutableMapOf<Long, Manga?>()

    init {
        screenModelScope.launchIO {
            activity = getReadingActivity.await()
            val library = getLibraryManga.await().distinctBy { it.id }
            val overview = LibraryOverview(
                inLibrary = library.size,
                started = library.count { it.hasStarted },
                completed = library.count { it.manga.status.toInt() == SManga.COMPLETED && it.unreadCount == 0L },
            )

            val days = activity.map { it.day() }.toSortedSet()
            val streakDays = streaks(days)
            val activityGrid = heatmap()

            mutableState.update {
                it.copy(
                    isLoading = false,
                    hasActivity = activity.isNotEmpty(),
                    currentStreak = streakDays.first,
                    longestStreak = streakDays.second,
                    heatmap = activityGrid,
                    overview = overview,
                )
            }
            computeRange(state.value.range)
        }
    }

    fun setRange(range: Range) {
        if (range == state.value.range) return
        mutableState.update { it.copy(range = range) }
        screenModelScope.launchIO { computeRange(range) }
    }

    private suspend fun computeRange(range: Range) {
        val today = LocalDate.now(zone)
        val start: LocalDate = when (range) {
            Range.Week -> today.minusDays(6)
            Range.Month -> today.minusDays(29)
            Range.Year -> today.withDayOfYear(1)
            Range.AllTime -> activity.minOfOrNull { it.day() } ?: today
        }
        val inRange = activity.filter { !it.day().isBefore(start) }

        val bars: List<Bar> = when (range) {
            Range.Week, Range.Month -> {
                val byDay = inRange.groupBy { it.day() }.mapValues { (_, v) -> v.sumOf { it.readDuration } }
                val count = ChronoUnit.DAYS.between(start, today).toInt() + 1
                (0 until count).map { offset ->
                    val day = start.plusDays(offset.toLong())
                    Bar(label = "${day.monthValue}/${day.dayOfMonth}", millis = byDay[day] ?: 0L)
                }
            }
            Range.Year -> {
                val byMonth = inRange.groupBy { YearMonth.from(it.day()) }
                    .mapValues { (_, v) -> v.sumOf { it.readDuration } }
                (1..12).map { month ->
                    Bar(label = month.toString(), millis = byMonth[YearMonth.of(today.year, month)] ?: 0L)
                }
            }
            Range.AllTime -> {
                val byYear = inRange.groupBy { it.day().year }.mapValues { (_, v) -> v.sumOf { it.readDuration } }
                (start.year..today.year).map { year -> Bar(label = year.toString(), millis = byYear[year] ?: 0L) }
            }
        }

        val byManga = inRange.groupBy { it.mangaId }
        val top = byManga
            .map { (mangaId, rows) -> mangaId to rows.sumOf { it.readDuration } }
            .filter { it.second > 0L }
            .sortedByDescending { it.second }
            .take(5)
            .mapNotNull { (mangaId, millis) ->
                val manga = mangaCache.getOrPut(mangaId) { getManga.await(mangaId) } ?: return@mapNotNull null
                TopSeries(manga = manga, millis = millis, chapters = byManga[mangaId]?.size ?: 0)
            }

        mutableState.update {
            if (it.range != range) return@update it
            it.copy(
                readingMillis = inRange.sumOf { row -> row.readDuration },
                rangeStart = start,
                rangeEnd = today,
                bars = bars.toImmutableList(),
                readingDays = inRange.map { row -> row.day() }.distinct().size,
                titlesRead = byManga.size,
                chaptersRead = inRange.size,
                topSeries = top.toImmutableList(),
            )
        }
    }

    private fun ReadingActivity.day(): LocalDate = Instant.ofEpochMilli(readAt).atZone(zone).toLocalDate()

    /** The current streak (up to today, or yesterday if nothing was read yet today) and the longest. */
    private fun streaks(days: Set<LocalDate>): Pair<Int, Int> {
        if (days.isEmpty()) return 0 to 0
        var longest = 0
        var run = 0
        var previous: LocalDate? = null
        for (day in days.sorted()) {
            run = if (previous != null && previous.plusDays(1) == day) run + 1 else 1
            longest = maxOf(longest, run)
            previous = day
        }
        val today = LocalDate.now(zone)
        var cursor = if (today in days) today else today.minusDays(1)
        var current = 0
        while (cursor in days) {
            current++
            cursor = cursor.minusDays(1)
        }
        return current to longest
    }

    /** The last 12 weeks, a column per week (Monday first), a level from 0 to 4 per day. */
    private fun heatmap(): ImmutableList<Int> {
        val today = LocalDate.now(zone)
        val firstMonday = today.minusDays((today.dayOfWeek.value - 1).toLong()).minusWeeks(11)
        val byDay = activity.groupBy { it.day() }.mapValues { (_, v) -> v.sumOf { it.readDuration } }
        val max = byDay.filterKeys { !it.isBefore(firstMonday) }.values.maxOrNull() ?: 0L
        return (0 until 12 * 7).map { index ->
            val week = index / 7
            val dayOfWeek = index % 7
            val day = firstMonday.plusWeeks(week.toLong()).plusDays(dayOfWeek.toLong())
            when {
                day.isAfter(today) -> -1
                max <= 0L -> 0
                else -> {
                    val millis = byDay[day] ?: 0L
                    if (millis <= 0L) 0 else (1 + (millis * 3 / max)).toInt().coerceIn(1, 4)
                }
            }
        }.toImmutableList()
    }

    enum class Range { Week, Month, Year, AllTime }

    @Immutable
    data class Bar(val label: String, val millis: Long)

    @Immutable
    data class TopSeries(val manga: Manga, val millis: Long, val chapters: Int)

    @Immutable
    data class LibraryOverview(val inLibrary: Int = 0, val started: Int = 0, val completed: Int = 0)

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val hasActivity: Boolean = false,
        val range: Range = Range.Month,
        val readingMillis: Long = 0L,
        val rangeStart: LocalDate? = null,
        val rangeEnd: LocalDate? = null,
        val bars: ImmutableList<Bar> = persistentListOf(),
        val currentStreak: Int = 0,
        val longestStreak: Int = 0,
        val readingDays: Int = 0,
        val titlesRead: Int = 0,
        val chaptersRead: Int = 0,
        /** 84 days, week by week; -1 for days still to come. */
        val heatmap: ImmutableList<Int> = persistentListOf(),
        val topSeries: ImmutableList<TopSeries> = persistentListOf(),
        val overview: LibraryOverview = LibraryOverview(),
    )
}
// KMK <--
