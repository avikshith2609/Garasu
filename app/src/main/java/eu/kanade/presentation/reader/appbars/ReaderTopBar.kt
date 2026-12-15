package eu.kanade.presentation.reader.appbars

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.DropdownMenu
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassIconButton
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource

private val ButtonSize = 44.dp
private val ButtonGap = 10.dp

/**
 * KMK: Garasu's reader top bar, as in Tachimanga: a round glass back button at the start, the chapter
 * on a glass capsule in the middle (as wide as its text; tap for the chapters, hold for the entry), and
 * round glass buttons at the end.
 */
@Composable
fun ReaderTopBar(
    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
    // KMK -->
    onClickTitle: (() -> Unit)? = null,
    onLongClickTitle: (() -> Unit)? = null,
    toolsExpanded: Boolean = false,
    onToggleTools: (() -> Unit)? = null,
    // KMK <--
) {
    val style = GlassDefaults.chrome()
    val overflow = listOfNotNull(
        onOpenInWebView?.let { MR.strings.action_open_in_web_view to it },
        onOpenInBrowser?.let { MR.strings.action_open_in_browser to it },
        onShare?.let { MR.strings.action_share to it },
    )
    val endButtons = 1 + (if (onToggleTools != null) 1 else 0) + (if (overflow.isNotEmpty()) 1 else 0)
    val sideWidth = ButtonSize * endButtons + ButtonGap * endButtons

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.statusBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        GlassIconButton(
            onClick = navigateUp,
            size = ButtonSize,
            style = style,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(MR.strings.action_bar_up_description),
            )
        }

        // The chapter, centred on the screen, as wide as it needs (no wider than the room between the buttons)
        val capsuleMax = (maxWidth - sideWidth * 2).coerceAtLeast(120.dp)
        GlassSurface(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = capsuleMax)
                .height(ButtonSize),
            style = style,
        ) {
            Row(
                modifier = Modifier
                    .combinedClickable(
                        enabled = onClickTitle != null || onLongClickTitle != null,
                        onClick = { onClickTitle?.invoke() },
                        onLongClick = onLongClickTitle,
                    )
                    .padding(start = 18.dp, end = 12.dp)
                    .align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.widthIn(max = capsuleMax - 52.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = chapterTitle ?: mangaTitle.orEmpty(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chapterTitle != null && !mangaTitle.isNullOrBlank()) {
                        Text(
                            text = mangaTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalContentColor.current.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onClickTitle != null) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .size(18.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            horizontalArrangement = Arrangement.spacedBy(ButtonGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onToggleTools != null) {
                GlassIconButton(
                    onClick = onToggleTools,
                    size = ButtonSize,
                    style = style,
                    contentColor = if (toolsExpanded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ) {
                    Icon(imageVector = Icons.Outlined.Tune, contentDescription = null)
                }
            }

            GlassIconButton(
                onClick = onToggleBookmarked,
                size = ButtonSize,
                style = style,
            ) {
                Icon(
                    imageVector = if (bookmarked) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                    contentDescription = stringResource(
                        if (bookmarked) MR.strings.action_remove_bookmark else MR.strings.action_bookmark,
                    ),
                )
            }

            if (overflow.isNotEmpty()) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    GlassIconButton(onClick = { expanded = true }, size = ButtonSize, style = style) {
                        Icon(
                            imageVector = Icons.Outlined.MoreHoriz,
                            contentDescription = stringResource(MR.strings.action_menu_overflow_description),
                        )
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        overflow.forEach { (title, onClick) ->
                            DropdownMenuItem(
                                text = { Text(text = stringResource(title)) },
                                onClick = {
                                    expanded = false
                                    onClick()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
