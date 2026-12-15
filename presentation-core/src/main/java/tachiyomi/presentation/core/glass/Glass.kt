package tachiyomi.presentation.core.glass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// KMK -->
/** How real the glass can be on this device. */
internal enum class GlassTier {
    /** Android 13+: the lens shader over a blurred backdrop. */
    Lens,

    /** Android 12: a blurred, more vivid backdrop under a tint, no lens. */
    Blur,

    /** Android 11 and older, or no backdrop: a translucent fill and a rim. */
    None,
}

internal object GlassCapabilities {
    /** A driver that can't compile or run the lens: blurred glass from then on. */
    @Volatile
    var lensBroken: Boolean = false

    val tier: GlassTier
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !lensBroken -> GlassTier.Lens
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> GlassTier.Blur
            else -> GlassTier.None
        }
}

/**
 * Draws Liquid Glass behind this element: [backdrop] seen through a rounded piece of glass with
 * [cornerRadius] ([Dp.Infinity] for a capsule), in [style].
 *
 * The element must not be inside the content [backdrop] records.
 */
@Composable
fun Modifier.glass(
    style: GlassStyle,
    cornerRadius: Dp = Dp.Infinity,
    backdrop: GlassBackdrop? = LocalGlassBackdrop.current,
    pressed: Boolean = false,
): Modifier {
    val enabled = LocalGlassEnabled.current
    val layer = rememberGraphicsLayer()
    val state = remember { GlassState() }
    val source = if (enabled) backdrop else null
    return this
        .onGloballyPositioned { state.positionInWindow = it.positionInWindow() }
        .drawBehind {
            state.draw(
                scope = this,
                layer = layer,
                style = style,
                cornerRadius = cornerRadius,
                backdrop = source,
                pressed = pressed,
            )
        }
}

/**
 * A surface of Liquid Glass: [content] on glass in [style], with [contentColor] for icons and text.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    style: GlassStyle = GlassDefaults.chrome(),
    cornerRadius: Dp = Dp.Infinity,
    shadowElevation: Dp = 0.dp,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    backdrop: GlassBackdrop? = LocalGlassBackdrop.current,
    pressed: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = if (cornerRadius == Dp.Infinity) CircleShape else RoundedCornerShape(cornerRadius)
    val shadow = if (shadowElevation > 0.dp) {
        Modifier.shadow(
            elevation = shadowElevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (style.isDark) 0.5f else 0.22f),
            spotColor = Color.Black.copy(alpha = if (style.isDark) 0.5f else 0.22f),
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .then(shadow)
            .glass(style = style, cornerRadius = cornerRadius, backdrop = backdrop, pressed = pressed)
            .clip(shape),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

internal class GlassState {

    var positionInWindow by mutableStateOf(Offset.Zero)

    private var shader: Any? = null // RuntimeShader (API 33+)
    private var effectKey: EffectKey? = null
    private var roundRectPath = Path()
    private var pathKey: Pair<Size, Float>? = null

    fun draw(
        scope: DrawScope,
        layer: GraphicsLayer,
        style: GlassStyle,
        cornerRadius: Dp,
        backdrop: GlassBackdrop?,
        pressed: Boolean,
    ) = with(scope) {
        val width = size.width
        val height = size.height
        if (width < 1f || height < 1f) return@with
        val minDim = min(width, height)
        val radius = if (cornerRadius == Dp.Infinity) minDim / 2f else min(cornerRadius.toPx(), minDim / 2f)

        val tier = if (backdrop == null) GlassTier.None else GlassCapabilities.tier
        if (backdrop == null || tier == GlassTier.None) {
            drawFallback(style, radius)
            return@with
        }

        // Read here so this glass is drawn again when the backdrop asks for it
        @Suppress("UNUSED_VARIABLE")
        val invalidation = backdrop.invalidation

        try {
            val blurPx = style.blur.toPx()
            val margin = ceil(blurPx * 2f).toInt() + 2
            val offset = positionInWindow - backdrop.positionInWindow
            val layerSize = IntSize(ceil(width).toInt() + 2 * margin, ceil(height).toInt() + 2 * margin)
            val base = style.fallback.copy(alpha = 1f)
            layer.record(size = layerSize) {
                drawRect(base)
                translate(left = margin - offset.x, top = margin - offset.y) {
                    backdrop.drawBackdrop(this)
                }
            }

            val key = EffectKey(width, height, radius, style, pressed, tier, density)
            if (key != effectKey) {
                effectKey = key
                layer.renderEffect = if (tier == GlassTier.Lens) {
                    lensEffect(style, width, height, radius, blurPx, margin, layerSize, pressed)
                } else {
                    blurEffect(style, blurPx)
                }
            }

            if (tier == GlassTier.Lens) {
                translate(left = -margin.toFloat(), top = -margin.toFloat()) { drawLayer(layer) }
            } else {
                clipPath(roundRect(radius)) {
                    translate(left = -margin.toFloat(), top = -margin.toFloat()) { drawLayer(layer) }
                    drawRect(style.tint)
                    if (pressed) drawRect(Color.White.copy(alpha = 0.07f))
                }
                drawRim(style, radius)
            }
        } catch (e: RuntimeException) {
            // A driver that can't compile or run the lens: blurred glass from now on
            if (tier == GlassTier.Lens) GlassCapabilities.lensBroken = true
            effectKey = null
            drawFallback(style, radius)
        }
    }

    private fun DrawScope.roundRect(radius: Float): Path {
        val key = size to radius
        if (key != pathKey) {
            pathKey = key
            roundRectPath = Path().apply {
                addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius)))
            }
        }
        return roundRectPath
    }

    private fun DrawScope.drawFallback(style: GlassStyle, radius: Float) {
        drawRoundRect(color = style.fallback, cornerRadius = CornerRadius(radius))
        drawRim(style, radius)
    }

    private fun DrawScope.drawRim(style: GlassStyle, radius: Float) {
        if (style.rim <= 0f) return
        val strokeWidth = 1.dp.toPx()
        val strength = min(style.rim, 1.5f)
        val colors = if (style.isDark) {
            listOf(
                Color.White.copy(alpha = 0.30f * strength),
                Color.White.copy(alpha = 0.05f * strength),
                Color.White.copy(alpha = 0.18f * strength),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.85f * min(strength, 1f)),
                Color.Black.copy(alpha = 0.06f * strength),
                Color.White.copy(alpha = 0.6f * min(strength, 1f)),
            )
        }
        val inset = strokeWidth / 2f
        drawRoundRect(
            brush = Brush.linearGradient(colors = colors, start = Offset.Zero, end = Offset(size.width, size.height)),
            topLeft = Offset(inset, inset),
            size = Size(size.width - strokeWidth, size.height - strokeWidth),
            cornerRadius = CornerRadius(max(0f, radius - inset)),
            style = Stroke(width = strokeWidth),
        )
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun blurEffect(style: GlassStyle, blurPx: Float): androidx.compose.ui.graphics.RenderEffect? {
        val saturation = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(style.saturation) })
        val effect = if (blurPx > 0.5f) {
            android.graphics.RenderEffect.createColorFilterEffect(
                saturation,
                android.graphics.RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP),
            )
        } else {
            android.graphics.RenderEffect.createColorFilterEffect(saturation)
        }
        return effect.asComposeRenderEffect()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun DrawScope.lensEffect(
        style: GlassStyle,
        width: Float,
        height: Float,
        radius: Float,
        blurPx: Float,
        margin: Int,
        layerSize: IntSize,
        pressed: Boolean,
    ): androidx.compose.ui.graphics.RenderEffect {
        val lens = (shader as? RuntimeShader) ?: RuntimeShader(GLASS_LENS_AGSL).also { shader = it }
        val minDim = min(width, height)
        val dp = density
        // Lens sized to the piece: smaller controls bend less (as Liquid Glass Android's adaptive scale)
        val bevel = max(2f, min(16f * dp, minDim * 0.3f))
        val refract = min(48f * dp, 0.7f * minDim * min(1f, minDim / (110f * dp))) * style.refraction
        val rimBand = max(2f, min(2.5f * dp, minDim * 0.05f))
        lens.setFloatUniform("margin", margin.toFloat())
        lens.setFloatUniform("viewSize", width, height)
        lens.setFloatUniform("radius", radius)
        lens.setFloatUniform("bevel", bevel)
        lens.setFloatUniform("refractPx", refract)
        lens.setFloatUniform("falloff", 2f)
        lens.setFloatUniform("sampleHi", layerSize.width - 0.5f, layerSize.height - 0.5f)
        lens.setFloatUniform("dispersion", 0.12f)
        lens.setFloatUniform("lightDir", 0.866f, 0.5f)
        lens.setFloatUniform("specStrength", style.rim)
        lens.setFloatUniform("rimBandMax", rimBand)
        lens.setFloatUniform("tintColor", style.tint.red, style.tint.green, style.tint.blue, style.tint.alpha)
        lens.setFloatUniform("dimAmount", style.dim)
        lens.setFloatUniform("satFactor", style.saturation)
        lens.setFloatUniform("press", if (pressed) 1f else 0f)
        var effect = android.graphics.RenderEffect.createRuntimeShaderEffect(lens, "content")
        if (blurPx > 0.5f) {
            effect = android.graphics.RenderEffect.createChainEffect(
                effect,
                android.graphics.RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP),
            )
        }
        return effect.asComposeRenderEffect()
    }

    private data class EffectKey(
        val width: Float,
        val height: Float,
        val radius: Float,
        val style: GlassStyle,
        val pressed: Boolean,
        val tier: GlassTier,
        val density: Float,
    )
}
// KMK <--
