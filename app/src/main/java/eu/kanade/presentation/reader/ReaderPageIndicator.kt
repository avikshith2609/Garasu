package eu.kanade.presentation.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.util.upscale.GarasuNpu
import eu.kanade.tachiyomi.util.upscale.GarasuPageUpscaler
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderPageIndicator(
    // SY -->
    currentPage: String,
    // SY <--
    totalPages: Int,
    modifier: Modifier = Modifier,
    // KMK -->
    /** Garasu: whether the page is upscaled; null shows no badge. */
    upscaled: Boolean? = null,
    /** Garasu: for an original page, how far its chapter's upscaling is (shown instead of "Original"). */
    upscaleProgress: String? = null,
    /** Garasu: where an upscaled page was upscaled (the NPU or the GPU), if known. */
    upscaledOn: GarasuNpu.Accelerator? = null,
    /** Garasu: with how many bits it was upscaled (8, 16, or 32 for full precision), if known. */
    upscaledBits: Int? = null,
    /** Garasu: why an original page is kept as it is for good (a GarasuPageUpscaler.Kept tag), if it is. */
    keptReason: String? = null,
    // KMK <--
) {
    // KMK -->
    val showNumber = currentPage.isNotEmpty() && totalPages > 0
    if (!showNumber && upscaled == null) return
    // KMK <--

    val text = "$currentPage / $totalPages"

    // KMK -->
    // Garasu: the page number sits on a small glass capsule instead of outlined text
    GlassSurface(
        modifier = modifier.padding(bottom = 8.dp),
        style = GlassDefaults.bar(),
        shadowElevation = 4.dp,
        // The pages are only recorded while the menu is open; the capsule uses the plain glass tint
        backdrop = null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showNumber) {
                Text(
                    text = text,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.labelMedium.fontSize,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                )
            }
            if (upscaled != null) {
                if (showNumber) {
                    Box(
                        modifier = Modifier
                            .size(3.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)),
                    )
                }
                // Upscaled pages get the accent colour and a sparkle; originals a muted label
                val color = if (upscaled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                }
                Icon(
                    imageVector = if (upscaled) Icons.Filled.AutoAwesome else Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(14.dp),
                )
                val label = when {
                    // With how many bits too, where it's known (a quick 8-bit page, then its 16-bit replacement)
                    // KMK -->
                    upscaled && upscaledOn == GarasuNpu.Accelerator.Npu &&
                        upscaledBits == GarasuPageUpscaler.MIXED_BITS ->
                        stringResource(KMR.strings.garasu_upscale_badge_upscaled_npu_mixed)
                    // KMK <--
                    upscaled && upscaledOn == GarasuNpu.Accelerator.Npu && upscaledBits != null ->
                        stringResource(KMR.strings.garasu_upscale_badge_upscaled_npu_bits, upscaledBits)
                    upscaled && upscaledOn == GarasuNpu.Accelerator.Gpu && upscaledBits != null ->
                        stringResource(KMR.strings.garasu_upscale_badge_upscaled_gpu_bits, upscaledBits)
                    upscaled && upscaledOn == GarasuNpu.Accelerator.Npu ->
                        stringResource(KMR.strings.garasu_upscale_badge_upscaled_npu)
                    upscaled && upscaledOn == GarasuNpu.Accelerator.Gpu ->
                        stringResource(KMR.strings.garasu_upscale_badge_upscaled_gpu)
                    // (pages say where they were upscaled since r101: one that doesn't is an older version's)
                    upscaled -> stringResource(KMR.strings.garasu_upscale_badge_older)
                    keptReason == GarasuPageUpscaler.Kept.Animated.tag ->
                        stringResource(KMR.strings.garasu_upscale_badge_kept_animated)
                    keptReason == GarasuPageUpscaler.Kept.Size.tag ->
                        stringResource(KMR.strings.garasu_upscale_badge_kept_size)
                    keptReason == GarasuPageUpscaler.Kept.Unreadable.tag ->
                        stringResource(KMR.strings.garasu_upscale_badge_kept_unreadable)
                    upscaleProgress != null -> upscaleProgress
                    else -> stringResource(KMR.strings.garasu_upscale_badge_original)
                }
                Text(
                    text = label,
                    color = color,
                    fontSize = MaterialTheme.typography.labelMedium.fontSize,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
    // KMK <--
}

@PreviewLightDark
@Composable
private fun ReaderPageIndicatorPreview() {
    TachiyomiPreviewTheme {
        Surface {
            ReaderPageIndicator(currentPage = "10", totalPages = 69, upscaled = true)
        }
    }
}
