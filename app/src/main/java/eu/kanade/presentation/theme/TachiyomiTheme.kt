package eu.kanade.presentation.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.DynamicMaterialExpressiveTheme
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.colorscheme.BaseColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinColorScheme
import eu.kanade.presentation.theme.colorscheme.CloudflareColorScheme
import eu.kanade.presentation.theme.colorscheme.CottoncandyColorScheme
import eu.kanade.presentation.theme.colorscheme.CustomColorScheme
import eu.kanade.presentation.theme.colorscheme.DoomColorScheme
import eu.kanade.presentation.theme.colorscheme.GarasuColorScheme
import eu.kanade.presentation.theme.colorscheme.GreenAppleColorScheme
import eu.kanade.presentation.theme.colorscheme.LavenderColorScheme
import eu.kanade.presentation.theme.colorscheme.MatrixColorScheme
import eu.kanade.presentation.theme.colorscheme.MidnightDuskColorScheme
import eu.kanade.presentation.theme.colorscheme.MochaColorScheme
import eu.kanade.presentation.theme.colorscheme.MonetColorScheme
import eu.kanade.presentation.theme.colorscheme.MonochromeColorScheme
import eu.kanade.presentation.theme.colorscheme.NordColorScheme
import eu.kanade.presentation.theme.colorscheme.SapphireColorScheme
import eu.kanade.presentation.theme.colorscheme.StrawberryColorScheme
import eu.kanade.presentation.theme.colorscheme.TachiyomiColorScheme
import eu.kanade.presentation.theme.colorscheme.TakoColorScheme
import eu.kanade.presentation.theme.colorscheme.TealTurqoiseColorScheme
import eu.kanade.presentation.theme.colorscheme.TidalWaveColorScheme
import eu.kanade.presentation.theme.colorscheme.YinYangColorScheme
import eu.kanade.presentation.theme.colorscheme.YotsubaColorScheme
import tachiyomi.presentation.core.glass.LocalGlassEnabled
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun TachiyomiTheme(
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val uiPreferences = Injekt.get<UiPreferences>()
    BaseTachiyomiTheme(
        appTheme = appTheme ?: uiPreferences.appTheme.get(),
        isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get(),
        content = content,
    )
}

// KMK -->
/** Theme based on Cover */
@Composable
fun TachiyomiTheme(
    seedColor: Color?,
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    typography: Typography = MaterialTheme.typography,
    content: @Composable () -> Unit,
) {
    if (seedColor == null) {
        TachiyomiTheme(appTheme, amoled, content)
    } else {
        val uiPreferences = Injekt.get<UiPreferences>()
        val isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get()
        DynamicMaterialExpressiveTheme(
            seedColor = seedColor,
            isAmoled = isAmoled,
            style = uiPreferences.themeCoverBasedStyle.get(),
            typography = typography,
            animate = true,
            // KMK -->
            content = { ProvideLiquidGlass(content) },
            // KMK <--
        )
    }
}
// KMK <--

@Composable
fun TachiyomiPreviewTheme(
    appTheme: AppTheme = AppTheme.DEFAULT,
    isAmoled: Boolean = false,
    content: @Composable () -> Unit,
) = BaseTachiyomiTheme(appTheme, isAmoled, content)

@Composable
private fun BaseTachiyomiTheme(
    appTheme: AppTheme,
    isAmoled: Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    MaterialExpressiveTheme(
        colorScheme = remember(appTheme, isDark, isAmoled) {
            getThemeColorScheme(
                context = context,
                appTheme = appTheme,
                isDark = isDark,
                isAmoled = isAmoled,
            )
        },
        // KMK -->
        content = { ProvideLiquidGlass(content) },
        // KMK <--
    )
}

// KMK -->
/**
 * Garasu's Liquid Glass setting, for all glass under it. With it on, the theme's panels (dialogs, sheets,
 * menus, cards, bars) are neutral glass tones instead of being tinted by the theme's colour; the accent
 * (buttons, switches, progress) keeps the theme's colour.
 */
@Composable
private fun ProvideLiquidGlass(content: @Composable () -> Unit) {
    val preference = remember { Injekt.get<UiPreferences>().garasuLiquidGlass }
    val enabled by preference.collectAsState()
    CompositionLocalProvider(LocalGlassEnabled provides enabled) {
        if (enabled) {
            val base = MaterialTheme.colorScheme
            MaterialExpressiveTheme(
                colorScheme = remember(base) { base.toGlass() },
                motionScheme = MaterialTheme.motionScheme,
                shapes = MaterialTheme.shapes,
                typography = MaterialTheme.typography,
                content = content,
            )
        } else {
            content()
        }
    }
}

/** The theme with neutral glass surfaces: greys like the glass, no tint from the theme's colour. */
private fun ColorScheme.toGlass(): ColorScheme {
    val dark = background.luminance() < 0.5f
    return if (dark) {
        val amoled = background.luminance() < 0.001f
        copy(
            background = if (amoled) Color.Black else Color(0xFF0E0E0E),
            onBackground = Color(0xFFE9E9E9),
            surface = if (amoled) Color.Black else Color(0xFF0E0E0E),
            onSurface = Color(0xFFE9E9E9),
            surfaceVariant = Color(0xFF2C2C2C),
            onSurfaceVariant = Color(0xFFA8A8A8),
            surfaceTint = Color(0xFF8E8E8E),
            inverseSurface = Color(0xFFE9E9E9),
            inverseOnSurface = Color(0xFF1C1C1C),
            surfaceDim = Color(0xFF0E0E0E),
            surfaceBright = Color(0xFF323232),
            surfaceContainerLowest = if (amoled) Color.Black else Color(0xFF0A0A0A),
            surfaceContainerLow = if (amoled) Color(0xFF0C0C0C) else Color(0xFF141414),
            surfaceContainer = if (amoled) Color(0xFF121212) else Color(0xFF1A1A1A),
            surfaceContainerHigh = if (amoled) Color(0xFF1A1A1A) else Color(0xFF222222),
            surfaceContainerHighest = if (amoled) Color(0xFF242424) else Color(0xFF2C2C2C),
            // Selected tabs, chips and tonal buttons: grey glass with a hint of the accent
            secondaryContainer = lerp(Color(0xFF383838), primary, 0.14f),
            onSecondaryContainer = Color(0xFFF2F2F2),
            outline = Color(0xFF767676),
            outlineVariant = Color(0xFF3A3A3A),
        )
    } else {
        copy(
            background = Color(0xFFF5F5F5),
            onBackground = Color(0xFF1C1C1C),
            surface = Color(0xFFF5F5F5),
            onSurface = Color(0xFF1C1C1C),
            surfaceVariant = Color(0xFFE4E4E4),
            onSurfaceVariant = Color(0xFF5E5E5E),
            surfaceTint = Color(0xFF8E8E8E),
            inverseSurface = Color(0xFF2C2C2C),
            inverseOnSurface = Color(0xFFF2F2F2),
            surfaceDim = Color(0xFFDBDBDB),
            surfaceBright = Color(0xFFFFFFFF),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF8F8F8),
            surfaceContainer = Color(0xFFEFEFEF),
            surfaceContainerHigh = Color(0xFFE9E9E9),
            surfaceContainerHighest = Color(0xFFE4E4E4),
            // Selected tabs, chips and tonal buttons: grey glass with a hint of the accent
            secondaryContainer = lerp(Color(0xFFE2E2E2), primary, 0.10f),
            onSecondaryContainer = Color(0xFF1C1C1C),
            outline = Color(0xFF8E8E8E),
            outlineVariant = Color(0xFFC9C9C9),
        )
    }
}
// KMK <--

private fun getThemeColorScheme(
    context: Context,
    appTheme: AppTheme,
    isDark: Boolean,
    isAmoled: Boolean,
): ColorScheme {
    val colorScheme = when (appTheme) {
        AppTheme.MONET -> {
            MonetColorScheme(context)
        }
        // KMK -->
        AppTheme.CUSTOM -> {
            val uiPreferences = Injekt.get<UiPreferences>()
            CustomColorScheme(
                seed = Color(uiPreferences.colorTheme.get()),
                style = uiPreferences.customThemeStyle.get(),
            )
        }
        // KMK <--
        else -> {
            colorSchemes.getOrDefault(appTheme, TachiyomiColorScheme)
        }
    }
    return colorScheme.getColorScheme(
        isDark = isDark,
        isAmoled = isAmoled,
        overrideDarkSurfaceContainers = appTheme != AppTheme.MONET,
    )
}

private val colorSchemes: Map<AppTheme, BaseColorScheme> = mapOf(
    // KMK -->
    AppTheme.GARASU to GarasuColorScheme,
    // KMK <--
    AppTheme.DEFAULT to TachiyomiColorScheme,
    AppTheme.CATPPUCCIN to CatppuccinColorScheme,
    AppTheme.GREEN_APPLE to GreenAppleColorScheme,
    AppTheme.LAVENDER to LavenderColorScheme,
    AppTheme.MIDNIGHT_DUSK to MidnightDuskColorScheme,
    AppTheme.MONOCHROME to MonochromeColorScheme,
    AppTheme.NORD to NordColorScheme,
    AppTheme.STRAWBERRY_DAIQUIRI to StrawberryColorScheme,
    AppTheme.TAKO to TakoColorScheme,
    AppTheme.TEALTURQUOISE to TealTurqoiseColorScheme,
    AppTheme.TIDAL_WAVE to TidalWaveColorScheme,
    AppTheme.YINYANG to YinYangColorScheme,
    AppTheme.YOTSUBA to YotsubaColorScheme,
    AppTheme.CLOUDFLARE to CloudflareColorScheme,
    AppTheme.COTTONCANDY to CottoncandyColorScheme,
    AppTheme.DOOM to DoomColorScheme,
    AppTheme.MATRIX to MatrixColorScheme,
    AppTheme.MOCHA to MochaColorScheme,
    AppTheme.SAPPHIRE to SapphireColorScheme,
)
