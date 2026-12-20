package eu.kanade.presentation.reader

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
/**
 * Garasu: a small glass capsule at the top of the reader saying whether the page being read is **Upscaled** (a
 * sparkle in the accent colour) or still the **Original**. Always shown for downloaded chapters: in the top
 * corner while reading, and under the back button while the menu is open.
 */
@Composable
fun UpscaledBadge(
    upscaled: Boolean,
    menuVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    // The top bar is 8 + 44 + 8 dp under the status bar
    val top by animateDpAsState(if (menuVisible) 64.dp else 8.dp, label = "upscaledBadgeTop")
    val color = if (upscaled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
    }
    GlassSurface(
        modifier = modifier
            .windowInsetsPadding(
                WindowInsets.statusBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(start = 12.dp, top = top),
        style = GlassDefaults.bar(),
        shadowElevation = 4.dp,
        // The pages are only recorded while the menu is open; the capsule uses the plain glass tint
        backdrop = null,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = if (upscaled) Icons.Filled.AutoAwesome else Icons.Outlined.AutoAwesome,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(14.dp),
            )
            val label = if (upscaled) {
                KMR.strings.garasu_upscale_badge_upscaled
            } else {
                KMR.strings.garasu_upscale_badge_original
            }
            Text(
                text = stringResource(label),
                color = color,
                fontSize = MaterialTheme.typography.labelMedium.fontSize,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
// KMK <--
