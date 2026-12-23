package eu.kanade.tachiyomi.ui.reader

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.PixelCopy
import android.view.ViewTreeObserver
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

// KMK -->
/**
 * Garasu: in split view the status bar stays, with the pages behind it (see setMenuVisibility in [ReaderActivity]).
 * Its icons turn dark over bright pages and light over dark ones: looked at once the pages have come to rest, and now
 * and then while they keep moving, as a look costs a little of a frame.
 */
class GarasuStatusBarIcons(
    private val activity: Activity,
    private val controller: WindowInsetsControllerCompat,
) {

    private val decor = activity.window.decorView
    private val handler = Handler(Looper.getMainLooper())

    /** What the theme has, for the menus. */
    private val themed = controller.isAppearanceLightStatusBars

    private val sample = createBitmap(COLUMNS, ROWS)
    private var overPages = false
    private var askedSince = 0L

    private val look = Runnable { look() }
    private val onDraw = ViewTreeObserver.OnDrawListener { ask() }

    /** Whether the bar is over pages now (otherwise it isn't there, or over the menus). */
    fun setOverPages(value: Boolean) {
        if (overPages == value) return
        overPages = value
        handler.removeCallbacks(look)
        askedSince = 0L
        if (value) {
            decor.viewTreeObserver.addOnDrawListener(onDraw)
            ask()
        } else {
            decor.viewTreeObserver.removeOnDrawListener(onDraw)
            controller.isAppearanceLightStatusBars = themed
        }
    }

    private fun ask() {
        val now = SystemClock.uptimeMillis()
        if (askedSince == 0L) askedSince = now
        handler.removeCallbacks(look)
        handler.postDelayed(look, if (now - askedSince > LONGEST) 0L else REST)
    }

    private fun look() {
        askedSince = 0L
        val height = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        if (!overPages || height <= 0 || decor.width <= 0 || activity.isDestroyed) return
        try {
            PixelCopy.request(
                activity.window,
                Rect(0, 0, decor.width, height),
                sample,
                { result -> if (result == PixelCopy.SUCCESS && overPages) decide() },
                handler,
            )
        } catch (_: IllegalArgumentException) {
            // Nothing drawn yet: the next frame asks again
        }
    }

    private fun decide() {
        val columns = iconColumns()
        var sum = 0f
        for (x in columns) {
            for (y in 0 until ROWS) {
                val color = sample.getPixel(x, y)
                sum += (Color.red(color) * 0.3f + Color.green(color) * 0.59f + Color.blue(color) * 0.11f) / 255f
            }
        }
        val bright = sum / (columns.size * ROWS)
        val dark = controller.isAppearanceLightStatusBars
        // (in between, they stay as they are)
        val wanted = if (dark) bright > 0.45f else bright > 0.55f
        if (wanted != dark) controller.isAppearanceLightStatusBars = wanted
    }

    /** Where the icons are: the clock's side of the screen, the battery's, or both, as far as this window has them. */
    private fun iconColumns(): List<Int> {
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        val screen = DisplayMetrics()
        @Suppress("DEPRECATION")
        decor.display?.getRealMetrics(screen)
        val margin = screen.widthPixels / 20
        val clock = location[0] <= margin
        val battery = location[0] + decor.width >= screen.widthPixels - margin
        return (0 until COLUMNS).filter {
            (clock && it < COLUMNS * 2 / 5) || (battery && it >= COLUMNS * 7 / 10) || (!clock && !battery)
        }
    }

    private companion object {
        const val COLUMNS = 40
        const val ROWS = 3

        /** How long the pages have to be still, and how long they can keep moving, before a look (ms). */
        const val REST = 120L
        const val LONGEST = 1_500L
    }
}
// KMK <--
