package tachiyomi.presentation.core.glass

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// KMK -->
/**
 * How a piece of glass looks.
 *
 * @param blur blur of what's behind, before the lens.
 * @param refraction how strongly the edge bends what's behind (0 = flat glass, 1 = Prism's lens).
 * @param tint colour mixed over what's behind, by its alpha.
 * @param dim darkening after the tint (0..1).
 * @param saturation vibrancy: how much more vivid muted colours behind become.
 * @param rim strength of the bright rim.
 * @param fallback what's drawn where real glass can't be (no backdrop, Android 11 and older, glass off).
 * @param isDark whether this glass is dark (for the rim and borders drawn around it).
 */
@Immutable
data class GlassStyle(
    val blur: Dp,
    val refraction: Float,
    val tint: Color,
    val dim: Float,
    val saturation: Float,
    val rim: Float,
    val fallback: Color,
    val isDark: Boolean,
)

/** Whether Liquid Glass is drawn at all (a setting: off draws plain translucent surfaces). */
val LocalGlassEnabled = compositionLocalOf { true }

object GlassDefaults {

    @Composable
    @ReadOnlyComposable
    fun isDarkTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

    /** Full-width bars that content scrolls under: frosted, flat, no rim. */
    @Composable
    @ReadOnlyComposable
    fun bar(): GlassStyle {
        val dark = isDarkTheme()
        val surface = MaterialTheme.colorScheme.surface
        return GlassStyle(
            blur = 22.dp,
            refraction = 0f,
            tint = surface.copy(alpha = if (dark) 0.62f else 0.66f),
            dim = 0f,
            saturation = 1.7f,
            rim = 0f,
            fallback = surface.copy(alpha = 0.94f),
            isDark = dark,
        )
    }

    /** Floating controls with labels (the tab bar, the reader's bars): the full lens, lightly frosted. */
    @Composable
    @ReadOnlyComposable
    fun chrome(): GlassStyle {
        val dark = isDarkTheme()
        val surface = MaterialTheme.colorScheme.surfaceContainer
        return GlassStyle(
            blur = 7.dp,
            refraction = 1f,
            tint = if (dark) {
                Color(0xFF101012).copy(alpha = 0.40f)
            } else {
                Color.White.copy(alpha = 0.46f)
            },
            dim = if (dark) 0.04f else 0f,
            saturation = 1.5f,
            rim = if (dark) 1.1f else 0.9f,
            fallback = surface.copy(alpha = 0.92f),
            isDark = dark,
        )
    }

    /** Small round buttons with only an icon: clear glass. */
    @Composable
    @ReadOnlyComposable
    fun clear(): GlassStyle {
        val dark = isDarkTheme()
        val surface = MaterialTheme.colorScheme.surfaceContainerHigh
        return GlassStyle(
            blur = 2.5.dp,
            refraction = 1f,
            tint = if (dark) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.28f),
            dim = if (dark) 0.10f else 0f,
            saturation = 1.4f,
            rim = 1.2f,
            fallback = surface.copy(alpha = 0.9f),
            isDark = dark,
        )
    }

    /** Panels and cards with a lot of text: frosted, a darker (or lighter) tint for legibility. */
    @Composable
    @ReadOnlyComposable
    fun frosted(): GlassStyle {
        val dark = isDarkTheme()
        val surface = MaterialTheme.colorScheme.surfaceContainerHigh
        return GlassStyle(
            blur = 20.dp,
            refraction = 0.5f,
            tint = if (dark) {
                Color(0xFF141416).copy(alpha = 0.55f)
            } else {
                Color.White.copy(alpha = 0.62f)
            },
            dim = 0f,
            saturation = 1.5f,
            rim = 1f,
            fallback = surface.copy(alpha = 0.96f),
            isDark = dark,
        )
    }

    /**
     * A translucent fill for a glass panel that sits on a blurred window (sheets and dialogs, whose window
     * blurs the app behind it), so it reads as frosted glass without a backdrop of its own.
     */
    @Composable
    @ReadOnlyComposable
    fun panelColor(blurBehind: Boolean): Color {
        val dark = isDarkTheme()
        val surface = MaterialTheme.colorScheme.surfaceContainerHigh
        return if (blurBehind) {
            surface.copy(alpha = if (dark) 0.72f else 0.78f)
        } else {
            surface.copy(alpha = 0.97f).compositeOver(MaterialTheme.colorScheme.background)
        }
    }
}
// KMK <--
