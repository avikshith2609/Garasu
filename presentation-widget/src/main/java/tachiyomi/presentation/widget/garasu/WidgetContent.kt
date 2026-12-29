package tachiyomi.presentation.widget.garasu

import android.content.Context
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import kotlinx.coroutines.flow.first
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.widget.BaseUpdatesGridGlanceWidget
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

enum class WidgetKind { ContinueReading, NewChapters }

/** A title on a widget. */
data class WidgetEntry(
    val mangaId: Long,
    /** The chapter that a tap opens in the reader; null opens the title's page. */
    val chapterId: Long?,
    val title: String,
    /** The chapter to read next, or how many new ones there are. */
    val line: String,
    /** The same in fewer words, under a narrow cover. */
    val shortLine: String,
    /** One more line, where there's room. */
    val detail: String?,
    /** How much of the title is read, from 0 to 1. */
    val progress: Float?,
    val cover: MangaCover?,
)

sealed interface WidgetContent {
    /** App lock is on: nothing of the library is shown. */
    data object Locked : WidgetContent
    data class Titles(val entries: List<WidgetEntry>) : WidgetContent
}

internal class WidgetContentLoader(
    private val context: Context,
    private val getHistory: GetHistory = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val getUpdates: GetUpdates = Injekt.get(),
    private val securityPreferences: SecurityPreferences = Injekt.get(),
) {
    suspend fun load(kind: WidgetKind, count: Int): WidgetContent {
        if (securityPreferences.useAuthenticator.get()) return WidgetContent.Locked
        return WidgetContent.Titles(
            when (kind) {
                WidgetKind.ContinueReading -> continueReading(count)
                WidgetKind.NewChapters -> newChapters(count)
            },
        )
    }

    /**
     * The titles read last, the same ones and in the same order as in History, each with the chapter that History would
     * open. One without a next chapter stays in its place too: it was just read, and it's missed when it isn't there.
     */
    private suspend fun continueReading(count: Int): List<WidgetEntry> {
        val history = getHistory.subscribe(
            query = "",
            unfinishedManga = null,
            unfinishedChapter = null,
            nonLibraryEntries = null,
        ).first()

        return history.take(count).map { item ->
            val next = getNextChapters.await(item.mangaId, item.chapterId, onlyUnread = false).firstOrNull()
            WidgetEntry(
                mangaId = next?.mangaId ?: item.mangaId,
                chapterId = next?.id,
                title = item.title,
                line = when {
                    next == null -> upToDate(item)
                    next.lastPageRead > 0 -> context.stringResource(
                        KMR.strings.garasu_widget_chapter_page,
                        next.shownName(),
                        (next.lastPageRead + 1).toString(),
                    )
                    else -> next.shownName()
                },
                shortLine = next?.shownName() ?: context.stringResource(KMR.strings.garasu_widget_up_to_date),
                detail = context.stringResource(
                    KMR.strings.garasu_widget_read_of,
                    item.readCountCalculated.toString(),
                    item.totalCountCalculated.toString(),
                ),
                progress = (item.readCountCalculated.toFloat() / item.totalCountCalculated.coerceAtLeast(1))
                    .coerceIn(0f, 1f),
                cover = item.coverData,
            )
        }
    }

    /** For a title without a next chapter: the last one read, and that there's nothing after it. */
    private fun upToDate(item: HistoryWithRelations): String {
        if (item.chapterNumber < 0) return context.stringResource(KMR.strings.garasu_widget_up_to_date)
        return context.stringResource(KMR.strings.garasu_widget_chapter_up_to_date, numbered(item.chapterNumber))
    }

    private fun Chapter.shownName(): String = if (isRecognizedNumber) numbered(chapterNumber) else name

    private fun numbered(number: Double): String =
        context.stringResource(MR.strings.display_mode_chapter, numberFormat.format(number))

    private suspend fun newChapters(count: Int): List<WidgetEntry> {
        return getUpdates.await(read = false, after = BaseUpdatesGridGlanceWidget.DateLimit.toEpochMilli())
            .groupBy { it.mangaId }
            .values
            .take(count)
            .map { chapters ->
                val newest = chapters.first()
                WidgetEntry(
                    mangaId = newest.mangaId,
                    chapterId = null,
                    title = newest.mangaTitle,
                    line = if (chapters.size == 1) {
                        newest.chapterName
                    } else {
                        context.pluralStringResource(
                            KMR.plurals.garasu_widget_new_count,
                            chapters.size,
                            chapters.size,
                        )
                    },
                    shortLine = if (chapters.size == 1) {
                        newest.chapterName
                    } else {
                        context.stringResource(KMR.strings.garasu_widget_new_short, chapters.size.toString())
                    },
                    detail = newest.chapterName.takeIf { chapters.size > 1 },
                    progress = null,
                    cover = newest.coverData,
                )
            }
    }

    private companion object {
        val numberFormat = DecimalFormat("#.###", DecimalFormatSymbols().apply { decimalSeparator = '.' })
    }
}
