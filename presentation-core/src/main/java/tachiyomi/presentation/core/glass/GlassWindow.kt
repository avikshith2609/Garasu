package tachiyomi.presentation.core.glass

import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

// KMK -->
/** Whether the window under this content blurs the app behind it (sheets drawn as frosted glass). */
val LocalWindowBlurBehind = compositionLocalOf { false }

/**
 * Blurs the app behind the dialog window this is called in (Android 12+, where the device allows
 * blurring across windows), so a translucent panel in it reads as frosted glass.
 *
 * @return whether the app behind is blurred.
 */
@Composable
fun rememberDialogWindowBlur(radius: Dp = 30.dp): Boolean {
    if (!LocalGlassEnabled.current || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return false
    val windowManager = view.context.getSystemService(WindowManager::class.java) ?: return false
    val supported = windowManager.isCrossWindowBlurEnabled
    val radiusPx = with(LocalDensity.current) { radius.roundToPx() }
    DisposableEffect(window, supported, radiusPx) {
        if (supported) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply {
                blurBehindRadius = radiusPx
                dimAmount = 0.28f
            }
        }
        onDispose {}
    }
    return supported
}
// KMK <--
