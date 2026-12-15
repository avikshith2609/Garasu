package tachiyomi.presentation.core.glass

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

// KMK -->
/**
 * What a piece of glass shows through it: the content behind it, drawn again under the glass with the
 * lens and the blur applied.
 */
@Stable
interface GlassBackdrop {

    /** Where the backdrop's top-left corner is in the window. */
    val positionInWindow: Offset

    /** Changes whenever the glass must be drawn again to show the backdrop as it is now. */
    val invalidation: Int

    /** Draws the backdrop with its top-left corner at the origin. */
    fun drawBackdrop(scope: DrawScope)
}

/** The backdrop for the glass inside a screen's bars, provided by the screen's scaffold. */
val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/**
 * Compose content as a backdrop: the content is recorded once into a [GraphicsLayer], drawn as
 * usual, and the glass over it draws the same layer again. The layer holds a list of drawing
 * commands, not pixels, so this costs little.
 *
 * Glass must not be inside the content it shows (it would show itself).
 */
@Stable
class LayerBackdrop internal constructor(
    internal val layer: GraphicsLayer,
) : GlassBackdrop {

    override var positionInWindow by mutableStateOf(Offset.Zero)
        internal set

    // The layer is a render node: the glass shows its newest content without being drawn again
    override val invalidation: Int get() = 0

    override fun drawBackdrop(scope: DrawScope) {
        with(scope) { drawLayer(layer) }
    }
}

@Composable
fun rememberLayerBackdrop(): LayerBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LayerBackdrop(layer) }
}

/** Records this content into [backdrop] so glass laid over it (but outside it) can show it. */
fun Modifier.glassSource(backdrop: LayerBackdrop): Modifier = this
    .onGloballyPositioned { backdrop.positionInWindow = it.positionInWindow() }
    .drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/**
 * An Android [View] as a backdrop (the reader's pages, which aren't Compose). The view is drawn
 * again into the glass, its children by reference to their own render nodes; while the glass is
 * shown, [Animate] redraws it each frame so it follows the pages.
 */
@Stable
class ViewBackdrop(private val view: View) : GlassBackdrop {

    private val location = IntArray(2)
    private var frame by mutableIntStateOf(0)

    override val positionInWindow: Offset
        get() {
            view.getLocationInWindow(location)
            return Offset(location[0].toFloat(), location[1].toFloat())
        }

    override val invalidation: Int get() = frame

    override fun drawBackdrop(scope: DrawScope) {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        scope.drawIntoCanvas { canvas -> view.draw(canvas.nativeCanvas) }
    }

    /** Keeps the glass over this view up to date while [active]. */
    @Composable
    fun Animate(active: Boolean) {
        LaunchedEffect(active) {
            while (active) {
                withFrameNanos { frame++ }
            }
        }
    }
}
// KMK <--
