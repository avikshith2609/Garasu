package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// KMK -->
/**
 * Garasu's own theme (the default): black, white and greys, with a brownish slate accent.
 */
internal object GarasuColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFC8BBAE),
        onPrimary = Color(0xFF2E2620),
        primaryContainer = Color(0xFF4A4037),
        onPrimaryContainer = Color(0xFFEDE3D9),
        inversePrimary = Color(0xFF6B5E53),
        secondary = Color(0xFFC8BBAE), // Unread badge
        onSecondary = Color(0xFF2E2620), // Unread badge text
        secondaryContainer = Color(0xFF3B3631), // Navigation bar selector pill & progress indicator (remaining)
        onSecondaryContainer = Color(0xFFEDE3D9), // Navigation bar selector icon
        tertiary = Color(0xFFA9A39D), // Downloaded badge
        onTertiary = Color(0xFF2A2622), // Downloaded badge text
        tertiaryContainer = Color(0xFF45403B),
        onTertiaryContainer = Color(0xFFE6E0DA),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF0E0E0E),
        onBackground = Color(0xFFE9E9E9),
        surface = Color(0xFF0E0E0E),
        onSurface = Color(0xFFE9E9E9),
        surfaceVariant = Color(0xFF2C2C2C),
        onSurfaceVariant = Color(0xFFA8A8A8),
        surfaceTint = Color(0xFF8E8E8E),
        outline = Color(0xFF767676),
        outlineVariant = Color(0xFF3A3A3A),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFE9E9E9),
        inverseOnSurface = Color(0xFF1C1C1C),
        surfaceDim = Color(0xFF0E0E0E),
        surfaceBright = Color(0xFF323232),
        surfaceContainerLowest = Color(0xFF0A0A0A),
        surfaceContainerLow = Color(0xFF141414),
        surfaceContainer = Color(0xFF1A1A1A),
        surfaceContainerHigh = Color(0xFF222222),
        surfaceContainerHighest = Color(0xFF2C2C2C),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF6B5E53),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFE7DED5),
        onPrimaryContainer = Color(0xFF2A221C),
        inversePrimary = Color(0xFFC8BBAE),
        secondary = Color(0xFF6B5E53), // Unread badge
        onSecondary = Color(0xFFFFFFFF), // Unread badge text
        secondaryContainer = Color(0xFFE6E0DA), // Navigation bar selector pill & progress indicator (remaining)
        onSecondaryContainer = Color(0xFF2A221C), // Navigation bar selector icon
        tertiary = Color(0xFF6E6862), // Downloaded badge
        onTertiary = Color(0xFFFFFFFF), // Downloaded badge text
        tertiaryContainer = Color(0xFFE4E0DC),
        onTertiaryContainer = Color(0xFF26221E),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF5F5F5),
        onBackground = Color(0xFF1C1C1C),
        surface = Color(0xFFF5F5F5),
        onSurface = Color(0xFF1C1C1C),
        surfaceVariant = Color(0xFFE4E4E4),
        onSurfaceVariant = Color(0xFF5E5E5E),
        surfaceTint = Color(0xFF8E8E8E),
        outline = Color(0xFF8E8E8E),
        outlineVariant = Color(0xFFC9C9C9),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF2C2C2C),
        inverseOnSurface = Color(0xFFF2F2F2),
        surfaceDim = Color(0xFFDBDBDB),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF8F8F8),
        surfaceContainer = Color(0xFFEFEFEF),
        surfaceContainerHigh = Color(0xFFE9E9E9),
        surfaceContainerHighest = Color(0xFFE4E4E4),
    )
}
// KMK <--
