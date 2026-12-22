package eu.kanade.tachiyomi.util.upscale

import android.graphics.Bitmap
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Evens out faint shading in upscaled pages (dark gradients, fades to black), where rounding shows as bands and tinted
 * patches: garasu_gradients.h. Works on the CPU, on a page the NPU is done with.
 */
object GarasuGradients {

    /** Its version, in the name pages upscaled while reading are kept under: raise it when the result changes. */
    const val VERSION = 1

    private val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)

    /** Evens out [page] in place; false if it couldn't be done (the page stays as it was). */
    fun even(page: Bitmap): Boolean {
        if (page.config != Bitmap.Config.ARGB_8888 || !page.isMutable) return false
        return try {
            nativeEven(page, threads)
        } catch (e: UnsatisfiedLinkError) {
            // (the library loads with the upscaler: a page that was upscaled has it)
            logcat(LogPriority.WARN, e) { "Garasu: faint shading can't be evened out" }
            false
        }
    }

    private external fun nativeEven(bitmap: Bitmap, threads: Int): Boolean
}
