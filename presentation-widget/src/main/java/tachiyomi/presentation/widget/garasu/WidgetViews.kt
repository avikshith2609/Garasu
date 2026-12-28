package tachiyomi.presentation.widget.garasu

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.TextAppearanceSpan
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.LayoutRes
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.widget.R

/**
 * Draws a widget. The root of every layout is `@android:id/background`: One UI Home looks for that view, blurs the
 * wallpaper behind it if its color is partly see-through, and rounds its corners like those of its own widgets.
 */
class WidgetViews(
    private val context: Context,
    private val kind: WidgetKind,
    private val palettes: WidgetPalettes,
    private val fontScale: Float = context.resources.configuration.fontScale,
    /** The title's cover for a plan, or null while there's none. */
    private val cover: (WidgetEntry, WidgetPlan) -> Bitmap?,
) {
    private val palette: WidgetPalette
        get() {
            val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return if (mode == Configuration.UI_MODE_NIGHT_YES) palettes.dark else palettes.light
        }

    fun build(content: WidgetContent, size: SizeF): RemoteViews {
        val entries = (content as? WidgetContent.Titles)?.entries.orEmpty()
        if (entries.isEmpty()) return message(content)
        return when (val plan = WidgetPlan.of(size.width, size.height, fontScale, entries.size)) {
            is WidgetPlan.Strip -> strip(plan, entries)
            is WidgetPlan.Small -> small(plan, entries.first())
            is WidgetPlan.Hero -> hero(plan, entries)
            is WidgetPlan.Grid -> grid(plan, entries)
        }
    }

    private fun strip(plan: WidgetPlan.Strip, entries: List<WidgetEntry>): RemoteViews {
        val root = root(R.layout.garasu_widget_strip)
        root.removeAllViews(R.id.garasu_widget_items)
        entries.take(plan.columns).forEach { entry ->
            val item = views(R.layout.garasu_widget_strip_item)
            item.cover(R.id.garasu_widget_cover, entry, plan)
            item.text(R.id.garasu_widget_title, entry.title) { it.text }
            item.text(R.id.garasu_widget_line, entry.line) { it.secondary }
            if (plan.button && entry.chapterId != null) {
                item.setViewVisibility(R.id.garasu_widget_play, View.VISIBLE)
                item.playButton()
            }
            item.setOnClickPendingIntent(R.id.garasu_widget_item, open(entry))
            root.addView(R.id.garasu_widget_items, item)
        }
        return root
    }

    private fun small(plan: WidgetPlan.Small, entry: WidgetEntry): RemoteViews {
        val root = views(R.layout.garasu_widget_small)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The cover is all there is to see. Its corners are rounded here: the launcher might not do it for a widget
            // without a background
            root.setInt(android.R.id.background, "setBackgroundResource", R.drawable.garasu_widget_round)
        }
        // (always white: the text is over the cover, which is darkened there)
        root.cover(R.id.garasu_widget_cover, entry, plan)
        root.setTextViewText(R.id.garasu_widget_title, entry.title)
        root.setTextViewText(R.id.garasu_widget_line, entry.line)
        if (entry.progress != null) {
            root.setViewVisibility(R.id.garasu_widget_progress, View.VISIBLE)
            root.setProgressBar(R.id.garasu_widget_progress, 1000, (entry.progress * 1000).toInt(), false)
        }
        root.setOnClickPendingIntent(android.R.id.background, open(entry))
        return root
    }

    private fun hero(plan: WidgetPlan.Hero, entries: List<WidgetEntry>): RemoteViews {
        val root = root(R.layout.garasu_widget_hero)
        val entry = entries.first()
        root.cover(R.id.garasu_widget_cover, entry, plan)
        root.setViewVisibility(R.id.garasu_widget_label, if (plan.label) View.VISIBLE else View.GONE)
        root.text(R.id.garasu_widget_label, heading()) { it.secondary }
        root.setInt(R.id.garasu_widget_title, "setMaxLines", plan.titleLines)
        root.text(R.id.garasu_widget_title, entry.title) { it.text }
        root.text(R.id.garasu_widget_line, entry.line) { it.secondary }
        if (entry.progress != null) {
            root.setViewVisibility(R.id.garasu_widget_progress, View.VISIBLE)
            root.setProgressBar(R.id.garasu_widget_progress, 1000, (entry.progress * 1000).toInt(), false)
            root.tint(R.id.garasu_widget_progress, "setProgressTintList") { it.accent }
            root.tint(R.id.garasu_widget_progress, "setProgressBackgroundTintList") { it.button }
        } else {
            root.setViewVisibility(R.id.garasu_widget_detail, if (entry.detail == null) View.GONE else View.VISIBLE)
            root.text(R.id.garasu_widget_detail, entry.detail.orEmpty()) { it.secondary }
        }
        if (entry.chapterId != null) {
            root.setViewVisibility(R.id.garasu_widget_play, View.VISIBLE)
            root.playButton()
        }
        root.setOnClickPendingIntent(R.id.garasu_widget_item, open(entry))

        root.removeAllViews(R.id.garasu_widget_items)
        entries.drop(1).take(plan.more).forEach {
            val item = views(R.layout.garasu_widget_hero_more)
            item.cover(R.id.garasu_widget_cover, it, plan)
            item.setContentDescription(R.id.garasu_widget_cover, it.title)
            item.setOnClickPendingIntent(R.id.garasu_widget_cover, open(it))
            root.addView(R.id.garasu_widget_items, item)
        }
        return root
    }

    private fun grid(plan: WidgetPlan.Grid, entries: List<WidgetEntry>): RemoteViews {
        val root = root(R.layout.garasu_widget_grid)
        root.text(R.id.garasu_widget_heading, heading()) { it.text }
        root.setOnClickPendingIntent(R.id.garasu_widget_heading, openApp())
        if (kind == WidgetKind.NewChapters) {
            root.setViewVisibility(R.id.garasu_widget_refresh, View.VISIBLE)
            root.color(R.id.garasu_widget_refresh, "setColorFilter") { it.text }
            root.setContentDescription(
                R.id.garasu_widget_refresh,
                context.stringResource(MR.strings.action_update_library),
            )
            root.setOnClickPendingIntent(R.id.garasu_widget_refresh, refresh())
        }
        val narrow = plan.coverWidth < 118f * fontScale
        root.removeAllViews(R.id.garasu_widget_rows)
        repeat(plan.rows) { row ->
            val line = views(R.layout.garasu_widget_grid_row)
            line.removeAllViews(R.id.garasu_widget_row)
            repeat(plan.columns) { column ->
                // (an empty cell or row keeps its place, so that the covers keep their size)
                val cell = views(R.layout.garasu_widget_grid_cell)
                entries.getOrNull(row * plan.columns + column)?.let { entry ->
                    cell.cover(R.id.garasu_widget_cover, entry, plan)
                    cell.text(R.id.garasu_widget_title, entry.title) { it.text }
                    cell.text(R.id.garasu_widget_line, if (narrow) entry.shortLine else entry.line) { it.secondary }
                    cell.setOnClickPendingIntent(R.id.garasu_widget_item, open(entry))
                }
                line.addView(R.id.garasu_widget_row, cell)
            }
            root.addView(R.id.garasu_widget_rows, line)
        }
        return root
    }

    /** Nothing to show, or not to be shown. */
    private fun message(content: WidgetContent): RemoteViews {
        val text = when {
            content is WidgetContent.Locked -> KMR.strings.garasu_widget_locked
            kind == WidgetKind.ContinueReading -> KMR.strings.garasu_widget_continue_empty
            else -> KMR.strings.garasu_widget_new_empty
        }
        val root = root(R.layout.garasu_widget_message)
        root.color(R.id.garasu_widget_icon, "setColorFilter") { it.secondary }
        root.text(R.id.garasu_widget_title, context.stringResource(text)) { it.secondary }
        root.setOnClickPendingIntent(android.R.id.background, openApp())
        return root
    }

    private fun heading() = context.stringResource(
        when (kind) {
            WidgetKind.ContinueReading -> KMR.strings.garasu_widget_continue
            WidgetKind.NewChapters -> KMR.strings.garasu_widget_new
        },
    )

    // Drawing

    private fun views(@LayoutRes layout: Int) = RemoteViews(context.packageName, layout)

    private fun root(@LayoutRes layout: Int) = views(layout).apply {
        // (the layouts' own background, with its rounded corners, stays before Android 12: nothing rounds them there)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            color(android.R.id.background, "setBackgroundColor") { it.background }
        }
    }

    private fun RemoteViews.cover(id: Int, entry: WidgetEntry, plan: WidgetPlan) {
        val bitmap = cover(entry, plan)
        if (bitmap != null) {
            setImageViewBitmap(id, bitmap)
        } else {
            setImageViewResource(id, R.drawable.garasu_widget_no_cover)
        }
    }

    private fun RemoteViews.text(id: Int, text: String, color: (WidgetPalette) -> Int) {
        setTextViewText(id, if (palette.shadow) shadowed(text) else text)
        color(id, "setTextColor", color)
    }

    /** (A launcher can't be asked to draw a shadow, but it does draw the ones that are part of the text.) */
    private fun shadowed(text: String): CharSequence {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || text.isEmpty()) return text
        return SpannableString(text).apply {
            val shadow = TextAppearanceSpan(context, R.style.GarasuWidget_Shadow)
            setSpan(shadow, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    private fun RemoteViews.playButton() {
        color(R.id.garasu_widget_play, "setColorFilter") { it.text }
        tint(R.id.garasu_widget_play, "setBackgroundTintList") { it.button }
    }

    /** From Android 12, the launcher itself picks the color for light or dark mode, also when that changes. */
    private fun RemoteViews.color(id: Int, method: String, color: (WidgetPalette) -> Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorInt(id, method, color(palettes.light), color(palettes.dark))
        } else {
            setInt(id, method, color(palette))
        }
    }

    private fun RemoteViews.tint(id: Int, method: String, color: (WidgetPalette) -> Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorStateList(
                id,
                method,
                ColorStateList.valueOf(color(palettes.light)),
                ColorStateList.valueOf(color(palettes.dark)),
            )
        }
    }

    // Taps

    /** The chapter in the reader, or the title's page. */
    private fun open(entry: WidgetEntry): PendingIntent {
        // (extras don't tell two intents apart, categories do)
        val category = entry.mangaId.toString()
        if (entry.chapterId == null) {
            return activity(
                Intent(Constants.SHORTCUT_MANGA)
                    .setClassName(context, Constants.MAIN_ACTIVITY)
                    .putExtra(Constants.MANGA_EXTRA, entry.mangaId)
                    .addCategory(category),
            )
        }
        // The reader over the app's own screens: going back leads there, and not out of the app
        val app = Intent()
            .setClassName(context, Constants.MAIN_ACTIVITY)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        val reader = Intent(ACTION_READ)
            .setClassName(context, Constants.READER_ACTIVITY)
            .putExtra("manga", entry.mangaId)
            .putExtra("chapter", entry.chapterId)
            .addCategory(category)
        return PendingIntent.getActivities(context, 0, arrayOf(app, reader), FLAGS)
    }

    private fun openApp(): PendingIntent {
        val action = when (kind) {
            WidgetKind.ContinueReading -> Constants.SHORTCUT_HISTORY
            WidgetKind.NewChapters -> Constants.SHORTCUT_UPDATES
        }
        return activity(Intent(action).setClassName(context, Constants.MAIN_ACTIVITY))
    }

    private fun activity(intent: Intent): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        FLAGS,
    )

    private fun refresh(): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent().setClassName(context, Constants.WIDGET_REFRESH_RECEIVER),
        FLAGS,
    )

    private companion object {
        const val ACTION_READ = "app.garasu.widget.READ"
        const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}
