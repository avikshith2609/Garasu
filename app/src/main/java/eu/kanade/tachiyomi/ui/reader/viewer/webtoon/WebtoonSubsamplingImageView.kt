package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PaintFlagsDrawFilter
import android.util.AttributeSet
import android.view.MotionEvent
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView

/**
 * Implementation of subsampling scale image view that ignores all touch events, because the
 * webtoon viewer handles all the gestures.
 */
class WebtoonSubsamplingImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SubsamplingScaleImageView(context, attrs) {

    // KMK -->
    /**
     * Garasu: the image view draws pages with antialiased edges. When a page's edge lands between two pixels
     * (the strip zoomed out, or mid-scroll), that edge only partly covers its row and the dark background
     * shows through as a thin grey line between pages. Without edge antialiasing every row belongs wholly to
     * one page, so pages meet without a seam; pictures are still smoothed (bitmap filtering stays on).
     */
    private val seamlessEdges = PaintFlagsDrawFilter(Paint.ANTI_ALIAS_FLAG, 0)

    override fun onDraw(canvas: Canvas) {
        val previous = canvas.drawFilter
        canvas.drawFilter = seamlessEdges
        super.onDraw(canvas)
        canvas.drawFilter = previous
    }
    // KMK <--

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return false
    }
}
