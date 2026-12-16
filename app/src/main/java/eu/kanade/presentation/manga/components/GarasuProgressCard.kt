package eu.kanade.presentation.manga.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.GroupedCard
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.model.History
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat
import java.time.Instant

// KMK -->
/**
 * Garasu: how far along a series is, for the free space under the details on tablets: chapters read with a
 * bar, the last chapter read, time spent reading, when it joined the library, when the next chapter is
 * expected and how many chapters are downloaded.
 */
@Composable
fun GarasuProgressCard(
    manga: Manga,
    chapters: List<ChapterList.Item>,
    nextUpdate: Instant?,
    modifier: Modifier = Modifier,
) {
    if (chapters.isEmpty()) return

    val total = chapters.size
    val readCount = remember(chapters) { chapters.count { it.chapter.read } }
    val downloadedCount = remember(chapters) {
        chapters.count { it.downloadState == Download.State.DOWNLOADED }
    }
    val fraction = readCount.toFloat() / total
    val percent = remember(fraction) { NumberFormat.getPercentInstance().format(fraction) }

    // The history changes when a chapter is read, which changes the chapters too
    val history by produceState(initialValue = emptyList<History>(), manga.id, chapters) {
        value = withIOContext { Injekt.get<GetHistory>().await(manga.id) }
    }
    val lastRead = remember(history) { history.filter { it.readAt != null }.maxByOrNull { it.readAt!!.time } }
    val lastReadChapter = remember(lastRead, chapters) {
        lastRead?.let { entry -> chapters.firstOrNull { it.chapter.id == entry.chapterId }?.chapter }
    }
    val readingTime = remember(history) { history.sumOf { it.readDuration.coerceAtLeast(0L) } }

    GroupedCard(
        modifier = modifier,
        header = stringResource(KMR.strings.garasu_progress_title),
        trailingHeader = percent,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = stringResource(KMR.strings.garasu_progress_read, readCount, total),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }

        if (lastRead != null) {
            val chapterName = lastReadChapter?.name
            val date = relativeDateText(lastRead.readAt!!.time)
            ProgressRow(
                label = stringResource(KMR.strings.garasu_progress_last_read),
                value = if (chapterName != null) "$chapterName · $date" else date,
            )
        }
        if (readingTime >= 60_000L) {
            ProgressRow(
                label = stringResource(KMR.strings.garasu_reading_time),
                value = formatReadingTime(readingTime),
            )
        }
        if (manga.favorite && manga.dateAdded > 0L) {
            ProgressRow(
                label = stringResource(KMR.strings.garasu_progress_in_library),
                value = relativeDateText(manga.dateAdded),
            )
        }
        if (manga.favorite && nextUpdate != null && nextUpdate.isAfter(Instant.now())) {
            ProgressRow(
                label = stringResource(KMR.strings.garasu_progress_next_chapter),
                value = relativeDateText(nextUpdate.toEpochMilli()),
            )
        }
        if (downloadedCount > 0) {
            ProgressRow(
                label = stringResource(KMR.strings.garasu_progress_downloaded),
                value = pluralStringResource(
                    MR.plurals.manga_num_chapters,
                    downloadedCount,
                    downloadedCount.toString(),
                ),
            )
        }
    }
}

@Composable
private fun ProgressRow(label: String, value: String) {
    Column {
        HorizontalDivider(
            modifier = Modifier.padding(start = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun formatReadingTime(millis: Long): String {
    val totalMinutes = millis / 60_000L
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}
// KMK <--
