package tachiyomi.presentation.core.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// KMK -->
/**
 * A slider for glass: a thin neutral track (no tick marks, no accent colour) and a white knob that
 * grows while it's held, as on iOS, so it stays easy to see and to grab over any page.
 */
object GlassSliderDefaults {

    @Composable
    fun Thumb(interactionSource: MutableInteractionSource) {
        val dragged by interactionSource.collectIsDraggedAsState()
        val pressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (dragged || pressed) 1.3f else 1f,
            animationSpec = spring(dampingRatio = 0.6f, stiffness = 600f),
            label = "thumb",
        )
        Box(
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(elevation = 6.dp, shape = CircleShape)
                .background(Color.White, CircleShape)
                .border(width = 0.5.dp, color = Color.Black.copy(alpha = 0.08f), shape = CircleShape),
        )
    }

    @Composable
    fun Track(sliderState: SliderState) {
        val dark = GlassDefaults.isDarkTheme()
        val active = if (dark) Color.White.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.72f)
        val inactive = if (dark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.16f)
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val start = sliderState.valueRange.start
        val end = sliderState.valueRange.endInclusive
        val fraction = if (end > start) ((sliderState.value - start) / (end - start)).coerceIn(0f, 1f) else 0f
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
        ) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(color = inactive, cornerRadius = radius)
            val activeWidth = size.width * fraction
            if (activeWidth > 0f) {
                drawRoundRect(
                    color = active,
                    topLeft = Offset(if (rtl) size.width - activeWidth else 0f, 0f),
                    size = Size(activeWidth, size.height),
                    cornerRadius = radius,
                )
            }
        }
    }
}
// KMK <--
