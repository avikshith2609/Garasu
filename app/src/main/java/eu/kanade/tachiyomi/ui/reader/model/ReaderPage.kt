package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.util.upscale.GarasuNpu
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.InputStream

open class ReaderPage(
    index: Int,
    url: String = "",
    imageUrl: String? = null,
    // SY -->
    /** Value to check if this page is used to as if it was too wide */
    var shiftedPage: Boolean = false,
    /** Value to check if a page is can be doubled up, but can't because the next page is too wide */
    var isolatedPage: Boolean = false,
    // SY <--
    var stream: (() -> InputStream)? = null,

) : Page(index, url, imageUrl, null), ReaderItem {

    open lateinit var chapter: ReaderChapter

    /** Value to check if a page is too wide to be doubled up */
    var fullPage: Boolean = false
        set(value) {
            field = value
            if (value) shiftedPage = false
        }

    // KMK -->
    /** Garasu: whether the page shown is upscaled (null: not known yet, or upscaling is off). */
    val garasuUpscaled = MutableStateFlow<Boolean?>(null)

    /** Garasu: where it was upscaled (the NPU or the GPU), if that's known. */
    val garasuUpscaledOn = MutableStateFlow<GarasuNpu.Accelerator?>(null)

    /** Garasu: with how many bits it was upscaled (8, 16, or 32 for full precision), if that's known. */
    val garasuUpscaledBits = MutableStateFlow<Int?>(null)

    /** Garasu: the chapter's file already says how this page was upscaled (the reader leaves it as it is). */
    var garasuAtSource: Boolean = false

    /** Garasu: why this page is kept as it is for good (a [GarasuPageUpscaler.Kept] tag), if it is. */
    val garasuKept = MutableStateFlow<String?>(null)

    /** Garasu: bumped when a better upscale of this page is ready (its 16-bit version, after the quick one). */
    val garasuUpgrade = MutableStateFlow(0)
    // KMK <--
}
