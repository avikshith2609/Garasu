package eu.kanade.tachiyomi.ui.download

import android.content.res.ColorStateList
import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import eu.davidea.viewholders.FlexibleViewHolder
import eu.kanade.presentation.theme.colorscheme.AndroidViewColorScheme.Companion.setColors
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.databinding.DownloadItemBinding
import eu.kanade.tachiyomi.util.view.popupMenu

/**
 * Class used to hold the data of a download.
 * All the elements from the layout file "download_item" are available in this class.
 *
 * @param view the inflated view for this holder.
 * @constructor creates a new download holder.
 */
class DownloadHolder(private val view: View, val adapter: DownloadAdapter) :
    FlexibleViewHolder(view, adapter) {

    private val binding = DownloadItemBinding.bind(view)

    init {
        setDragHandleView(binding.reorder)
        binding.menu.setOnClickListener { it.post { showPopupMenu(it) } }
    }

    private lateinit var download: Download

    /**
     * Binds this holder with the given download.
     *
     * @param download The download to bind.
     */
    fun bind(download: Download) {
        this.download = download
        // Update the chapter name.
        binding.chapterTitle.text = download.chapter.name

        // Update the manga title
        binding.mangaFullTitle.text = download.manga.title

        // Update the progress bar and the number of downloaded pages
        val pages = download.pages
        if (pages == null) {
            binding.downloadProgress.progress = 0
            binding.downloadProgress.max = 1
            binding.downloadProgressText.text = ""
        } else {
            binding.downloadProgress.max = pages.size * 100
            notifyProgress()
            notifyDownloadedPages()
        }
        // KMK -->
        binding.downloadProgress.setColors(adapter.colorScheme)
        // Garasu: the upscaling's bar in the accent's companion colour, and each bar's icon in its colour
        binding.garasuUpscaleProgress.setColors(adapter.colorScheme)
        binding.garasuUpscaleProgress.setIndicatorColor(adapter.colorScheme.tertiary)
        binding.garasuDownloadIcon.imageTintList = ColorStateList.valueOf(adapter.colorScheme.primary)
        binding.garasuUpscaleIcon.imageTintList = ColorStateList.valueOf(adapter.colorScheme.tertiary)
        showUpscaling()
        // KMK <--
    }

    // KMK -->
    /**
     * Garasu: while its pages are upscaled as they download, two labelled bars (the download's, with an arrow, and
     * the upscaling's, with a sparkle), each with its own count; otherwise the one bar and the count at the top.
     */
    private fun showUpscaling() {
        val upscales = download.garasuUpscales && download.pages != null
        binding.downloadProgressText.isVisible = !upscales
        binding.garasuDownloadIcon.isVisible = upscales
        binding.garasuDownloadCount.isVisible = upscales
        binding.garasuUpscaleIcon.isVisible = upscales
        binding.garasuUpscaleProgress.isVisible = upscales
        binding.garasuUpscaleCount.isVisible = upscales
    }
    // KMK <--

    /**
     * Updates the progress bar of the download.
     */
    fun notifyProgress() {
        val pages = download.pages ?: return
        if (binding.downloadProgress.max == 1) {
            binding.downloadProgress.max = pages.size * 100
        }
        binding.downloadProgress.setProgressCompat(download.totalProgress, true)
        // KMK -->
        showUpscaling()
        if (download.garasuUpscales) {
            binding.garasuUpscaleProgress.max = pages.size
            binding.garasuUpscaleProgress.setProgressCompat(download.garasuUpscaledPages.value, true)
        }
        // KMK <--
    }

    /**
     * Updates the text field of the number of downloaded pages.
     */
    fun notifyDownloadedPages() {
        val pages = download.pages ?: return
        // KMK -->
        // Garasu: while it upscales them, the pages arrived and the pages upscaled, beside their bars
        showUpscaling()
        if (download.garasuUpscales) {
            binding.garasuDownloadCount.text = "${download.garasuArrivedImages}/${pages.size}"
            binding.garasuUpscaleCount.text = "${download.garasuUpscaledPages.value}/${pages.size}"
            return
        }
        // KMK <--
        binding.downloadProgressText.text = "${download.downloadedImages}/${pages.size}"
    }

    override fun onItemReleased(position: Int) {
        super.onItemReleased(position)
        adapter.downloadItemListener.onItemReleased(position)
        binding.container.isDragged = false
    }

    override fun onActionStateChanged(position: Int, actionState: Int) {
        super.onActionStateChanged(position, actionState)
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
            binding.container.isDragged = true
        }
    }

    private fun showPopupMenu(view: View) {
        view.popupMenu(
            menuRes = R.menu.download_single,
            initMenu = {
                findItem(R.id.move_to_top).isVisible = bindingAdapterPosition > 1
                findItem(R.id.move_to_bottom).isVisible =
                    bindingAdapterPosition != adapter.itemCount - 1
            },
            onMenuItemClick = {
                adapter.downloadItemListener.onMenuItemClick(bindingAdapterPosition, this)
            },
        )
    }
}
