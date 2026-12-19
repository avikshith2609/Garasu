package eu.kanade.presentation.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.util.fastMaxBy
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource
import java.math.RoundingMode
import java.text.NumberFormat

// KMK -->
// Garasu: the banners sit on the app's own surface (a glass capsule carries the message), so the strip under
// the status bar matches the screens instead of a bright accent colour
val DownloadedOnlyBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface
val IncognitoModeBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface
val IndexingBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface

val RestoringBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface
val SyncingBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface
val UpdatingBannerBackgroundColor
    @Composable get() = MaterialTheme.colorScheme.surface
// KMK <--

@Composable
fun WarningBanner(
    textRes: StringResource,
    modifier: Modifier = Modifier,
) {
    Text(
        text = stringResource(textRes),
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.error)
            .padding(16.dp),
        color = MaterialTheme.colorScheme.onError,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

// KMK -->
private val percentFormatter = NumberFormat.getPercentInstance().apply {
    roundingMode = RoundingMode.DOWN
    maximumFractionDigits = 0
}
// KMK <--

@Composable
fun AppStateBanners(
    downloadedOnlyMode: Boolean,
    incognitoMode: Boolean,
    indexing: Boolean,
    // KMK -->
    restoring: Boolean,
    syncing: Boolean,
    updating: Boolean,
    // KMK <--
    modifier: Modifier = Modifier,
    // KMK -->
    progress: Float? = null,
    // KMK <--
) {
    val density = LocalDensity.current
    val mainInsets = WindowInsets.statusBars
    val mainInsetsTop = mainInsets.getTop(density)
    SubcomposeLayout(modifier = modifier) { constraints ->
        val indexingPlaceable = subcompose(0) {
            AnimatedVisibility(
                // KMK -->
                visible = indexing || restoring || syncing || updating,
                // KMK <--
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                IndexingDownloadBanner(
                    modifier = Modifier.windowInsetsPadding(mainInsets),
                    // KMK -->
                    progress = progress.takeIf { updating || syncing || restoring },
                    // KMK <--
                    // KMK -->
                    text = when {
                        updating -> progress?.let {
                            stringResource(
                                MR.strings.notification_updating_progress,
                                percentFormatter.format(it),
                            )
                        } ?: stringResource(MR.strings.updating_library)
                        syncing -> progress?.let {
                            stringResource(MR.strings.syncing_library) + " (${percentFormatter.format(it)})"
                        } ?: stringResource(MR.strings.syncing_library)
                        restoring -> progress?.let {
                            stringResource(MR.strings.restoring_backup) + " (${percentFormatter.format(it)})"
                        } ?: stringResource(MR.strings.restoring_backup)
                        else -> stringResource(MR.strings.download_notifier_cache_renewal)
                    },
                    // KMK <--
                )
            }
        }.fastMap { it.measure(constraints) }
        val indexingHeight = indexingPlaceable.fastMaxBy { it.height }?.height ?: 0

        val downloadedOnlyPlaceable = subcompose(1) {
            AnimatedVisibility(
                visible = downloadedOnlyMode,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                val top = (mainInsetsTop - indexingHeight).coerceAtLeast(0)
                DownloadedOnlyModeBanner(
                    modifier = Modifier.windowInsetsPadding(WindowInsets(top = top)),
                )
            }
        }.fastMap { it.measure(constraints) }
        val downloadedOnlyHeight = downloadedOnlyPlaceable.fastMaxBy { it.height }?.height ?: 0

        val incognitoPlaceable = subcompose(2) {
            AnimatedVisibility(
                visible = incognitoMode,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                val top = (mainInsetsTop - indexingHeight - downloadedOnlyHeight).coerceAtLeast(0)
                IncognitoModeBanner(
                    modifier = Modifier.windowInsetsPadding(WindowInsets(top = top)),
                )
            }
        }.fastMap { it.measure(constraints) }
        val incognitoHeight = incognitoPlaceable.fastMaxBy { it.height }?.height ?: 0

        layout(constraints.maxWidth, indexingHeight + downloadedOnlyHeight + incognitoHeight) {
            indexingPlaceable.fastForEach {
                it.place(0, 0)
            }
            downloadedOnlyPlaceable.fastForEach {
                it.place(0, indexingHeight)
            }
            incognitoPlaceable.fastForEach {
                it.place(0, indexingHeight + downloadedOnlyHeight)
            }
        }
    }
}

@Composable
private fun DownloadedOnlyModeBanner(modifier: Modifier = Modifier) {
    // KMK -->
    GlassBannerStrip(color = DownloadedOnlyBannerBackgroundColor, modifier = modifier) {
        BannerText(text = stringResource(MR.strings.label_downloaded_only))
    }
    // KMK <--
}

@Composable
private fun IncognitoModeBanner(modifier: Modifier = Modifier) {
    // KMK -->
    GlassBannerStrip(color = IncognitoModeBannerBackgroundColor, modifier = modifier) {
        BannerText(text = stringResource(MR.strings.pref_incognito_mode))
    }
    // KMK <--
}

@Composable
private fun IndexingDownloadBanner(
    modifier: Modifier = Modifier,
    // KMK -->
    text: String = stringResource(MR.strings.download_notifier_cache_renewal),
    progress: Float? = null,
    // KMK <--
) {
    // KMK -->
    GlassBannerStrip(color = IndexingBannerBackgroundColor, modifier = modifier) {
        val ringModifier = Modifier.size(14.dp)
        val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
        if (progress != null) {
            CircularProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = ringModifier,
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.dp,
                trackColor = trackColor,
            )
        } else {
            CircularProgressIndicator(
                modifier = ringModifier,
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.dp,
                trackColor = trackColor,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        BannerText(text = text)
    }
    // KMK <--
}

// KMK -->
/**
 * Garasu: a strip in the app's surface colour (under the status bar) with the message on a small glass capsule
 * in the middle.
 */
@Composable
private fun GlassBannerStrip(
    color: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .background(color)
            .fillMaxWidth()
            .then(modifier)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlassSurface(
            style = GlassDefaults.chrome(),
            shadowElevation = 2.dp,
            backdrop = null,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

@Composable
private fun BannerText(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelMedium,
    )
}
// KMK <--
