@file:Suppress("PackageDirectoryMismatch")

package androidx.recyclerview.widget

import android.content.Context
import androidx.recyclerview.widget.RecyclerView.NO_POSITION

/**
 * Layout manager used by the webtoon viewer. Item prefetch is disabled because the extra layout
 * space feature is used which allows setting the image even if the holder is not visible,
 * avoiding (in most cases) black views when they are visible.
 *
 * This layout manager uses the same package name as the support library in order to use a package
 * protected method.
 */
class WebtoonLayoutManager(context: Context, private val extraLayoutSpace: Int) : LinearLayoutManager(context) {

    init {
        isItemPrefetchEnabled = false
    }

    // KMK -->
    /**
     * Garasu: how far ahead pages are laid out, and with that opened, where that's further than [extraLayoutSpace]
     * (chapters whose pages only have to be decoded).
     */
    var garasuAhead = 0

    /**
     * Garasu: where the last jump went, to an earlier page (-1) or a later one (1), so the pages on that side are the
     * ones to have ready; 0 since the strip was scrolled, whose direction is known here.
     */
    var garasuJumped = 0

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        if (garasuJumped == 0) return
        val ahead = maxOf(garasuAhead, this.extraLayoutSpace)
        extraLayoutSpace[0] = if (garasuJumped < 0) ahead else 0
        extraLayoutSpace[1] = if (garasuJumped < 0) this.extraLayoutSpace else ahead
    }
    // KMK <--

    /**
     * Returns the custom extra layout space.
     */
    @Deprecated("Deprecated in Java")
    override fun getExtraLayoutSpace(state: RecyclerView.State): Int {
        return /* KMK --> */ maxOf(garasuAhead, extraLayoutSpace) /* KMK <-- */
    }

    /**
     * Returns the position of the last item whose end side is visible on screen.
     */
    fun findLastEndVisibleItemPosition(): Int {
        ensureLayoutState()
        val callback = if (mOrientation == HORIZONTAL) {
            mHorizontalBoundCheck
        } else {
            mVerticalBoundCheck
        }.mCallback
        val start = callback.parentStart
        val end = callback.parentEnd
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i)!!
            val childStart = callback.getChildStart(child)
            val childEnd = callback.getChildEnd(child)
            if (childEnd <= end || childStart < start) {
                return getPosition(child)
            }
        }
        return NO_POSITION
    }
}
