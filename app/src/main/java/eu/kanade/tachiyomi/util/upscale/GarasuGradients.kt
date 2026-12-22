package eu.kanade.tachiyomi.util.upscale

import android.graphics.Bitmap
import android.os.Process
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Evens out faint shading in upscaled pages (dark gradients, fades to black, glows), where rounding and the page's own
 * compression show as bands, blocks and tinted patches, with a tiny model of its own: garasu_gradients.h, trained in
 * tools/shade. Works on the CPU, on a page the NPU is done with.
 */
object GarasuGradients {

    /** Its version, in the name pages upscaled while reading are kept under: raise it when the result changes. */
    const val VERSION = 2

    // (two: more finish a page sooner, but fill the fast cores the screen is drawn with)
    private const val THREADS = 2

    /** Whether the native library was loaded when a page was last evened out. */
    @Volatile
    private var loaded = false

    /**
     * Evens out [page] in place; false if it couldn't be done (the page stays as it was). [waitedFor]: a page on
     * screen waits for it; otherwise it gives way to everything on screen, and goes gently while the reader scrolls.
     */
    fun even(page: Bitmap, waitedFor: Boolean): Boolean {
        if (page.config != Bitmap.Config.ARGB_8888 || !page.isMutable) return false
        return try {
            nativeSetScrolling(GarasuChapterUpscaler.isScrolling())
            loaded = true
            giving(way = !waitedFor) { nativeEven(page, THREADS, waitedFor) }
        } catch (e: UnsatisfiedLinkError) {
            // (the library loads with the upscaler: a page that was upscaled has it)
            logcat(LogPriority.WARN, e) { "Garasu: faint shading can't be evened out" }
            false
        }
    }

    /** The reader started or stopped scrolling. */
    fun setScrolling(scrolling: Boolean) {
        if (loaded) nativeSetScrolling(scrolling)
    }

    private external fun nativeSetScrolling(scrolling: Boolean)
    private external fun nativeEven(bitmap: Bitmap, threads: Int, waitedFor: Boolean): Boolean
}

/**
 * [block] with this thread's priority lowered, if [way]: for heavy work on pages nobody waits for, so the screen, touch
 * and the page being read get the processor first. (Without it, a page finishing ahead of the reader froze scrolling
 * for a moment, and Android drops the glide after a swipe whose lift it hears about more than 40 ms late.)
 */
internal inline fun <T> giving(way: Boolean, block: () -> T): T {
    if (!way) return block()
    val before = Process.getThreadPriority(Process.myTid())
    if (before >= Process.THREAD_PRIORITY_BACKGROUND) return block()
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    try {
        return block()
    } finally {
        Process.setThreadPriority(before)
    }
}
