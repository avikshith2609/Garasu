package tachiyomi.presentation.widget.garasu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import tachiyomi.domain.manga.model.MangaCover
import kotlin.math.max
import androidx.core.graphics.drawable.toBitmap as drawableToBitmap

internal object WidgetCovers {

    /** The cover at exactly this size, with rounded corners, or null if it can't be loaded. */
    suspend fun load(context: Context, cover: MangaCover, width: Int, height: Int, radius: Float): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(cover)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .size(width, height)
            .build()
        val image = context.imageLoader.execute(request).image ?: return null
        return round(image.asDrawable(context.resources).drawableToBitmap(), width, height, radius)
    }

    internal fun round(source: Bitmap, width: Int, height: Int, radius: Float): Bitmap {
        val scale = max(width / source.width.toFloat(), height / source.height.toFloat())
        val matrix = Matrix().apply {
            setScale(scale, scale)
            // Where it's cut, more of the top stays: titles and faces are mostly there
            postTranslate((width - source.width * scale) / 2f, (height - source.height * scale) * 0.3f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(matrix)
            }
        }
        return createBitmap(width, height).also {
            Canvas(it).drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        }
    }
}
