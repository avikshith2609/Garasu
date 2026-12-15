package eu.kanade.presentation.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.waifu2x.GarasuSharpener
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
/**
 * Garasu: while the chapter just opened is being sharpened, the reader waits behind this (the pages
 * can't be scrolled), so nothing is sharpened or swapped while reading. "Read now" reads on at once.
 */
@Composable
fun GarasuSharpeningOverlay(modifier: Modifier = Modifier) {
    val progress by GarasuSharpener.readerProgress.collectAsState()
    val current = progress?.takeIf { it.waiting }
    // Kept while it fades out
    var shown by remember { mutableStateOf(current) }
    if (current != null) shown = current

    AnimatedVisibility(
        visible = current != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        val state = shown ?: return@AnimatedVisibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
                // Takes the touches, so the pages under it don't scroll
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = GlassDefaults.panelColor(false),
                border = BorderStroke(
                    width = 1.dp,
                    color = Color.White.copy(alpha = if (GlassDefaults.isDarkTheme()) 0.10f else 0.7f),
                ),
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = 380.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = stringResource(KMR.strings.garasu_sharpening_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(KMR.strings.garasu_sharpening_progress, state.done, state.total),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(
                        progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(KMR.strings.garasu_sharpening_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    FilledTonalButton(onClick = GarasuSharpener::readNow) {
                        Text(text = stringResource(KMR.strings.garasu_sharpening_read_now))
                    }
                }
            }
        }
    }
}
// KMK <--
