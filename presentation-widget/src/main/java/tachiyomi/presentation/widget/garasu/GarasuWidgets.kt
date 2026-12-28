package tachiyomi.presentation.widget.garasu

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.SizeF
import android.widget.RemoteViews
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.widget.UpdatesGridGlanceReceiver
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Garasu's home screen widgets, drawn and updated. */
object GarasuWidgets {

    private val mutex = Mutex()

    /** Draws every widget of this kind again. Costs nothing if there's none on the home screen. */
    suspend fun refresh(context: Context, kind: WidgetKind) {
        val receiver = when (kind) {
            WidgetKind.ContinueReading -> ContinueReadingWidgetReceiver::class.java
            WidgetKind.NewChapters -> UpdatesGridGlanceReceiver::class.java
        }
        val ids = AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, receiver)) ?: return
        update(context, kind, ids)
    }

    /**
     * Has the Continue reading widgets drawn again while the app goes to the background. As a broadcast, because
     * Android lets the app finish that; work of its own can be frozen halfway, and the widget would stay behind.
     */
    fun requestUpdate(context: Context) {
        val receiver = ComponentName(context, ContinueReadingWidgetReceiver::class.java)
        val ids = AppWidgetManager.getInstance(context)?.getAppWidgetIds(receiver) ?: return
        if (ids.isEmpty()) return
        context.sendBroadcast(
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .setComponent(receiver)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        )
    }

    suspend fun update(context: Context, kind: WidgetKind, widgetIds: IntArray) {
        if (widgetIds.isEmpty()) return
        val manager = AppWidgetManager.getInstance(context) ?: return
        mutex.withLock {
            withIOContext {
                val sizes = widgetIds.associateWith { sizes(manager, it) }
                val count = sizes.values.flatten().maxOf { plan(context, it).count }
                val content = WidgetContentLoader(context).load(kind, count)
                for ((id, widgetSizes) in sizes) {
                    try {
                        val views = draw(context, kind, content, widgetSizes, WidgetLook.load(context, id))
                        manager.updateAppWidget(id, views)
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to draw widget $id" }
                    }
                }
            }
        }
    }

    /** The widget as it's drawn for one size, for the preview in its settings. */
    internal suspend fun preview(context: Context, kind: WidgetKind, size: SizeF): (WidgetLook) -> RemoteViews {
        val content = WidgetContentLoader(context).load(kind, plan(context, size).count)
        val covers = covers(context, content, listOf(size))
        return { look -> WidgetViews(context, kind, look.palettes(context), cover = covers::of).build(content, size) }
    }

    private suspend fun draw(
        context: Context,
        kind: WidgetKind,
        content: WidgetContent,
        sizes: List<SizeF>,
        look: WidgetLook,
    ): RemoteViews {
        val covers = covers(context, content, sizes)
        val views = WidgetViews(context, kind, look.palettes(context), cover = covers::of)
        val drawn = sizes.associateWith { views.build(content, it) }
        return when {
            drawn.size == 1 -> drawn.values.first()
            // The launcher picks the one for the size it has, also when the device is turned
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> RemoteViews(drawn)
            // (then the sizes are the ones held sideways and upright)
            else -> RemoteViews(drawn.getValue(sizes[0]), drawn.getValue(sizes[1]))
        }
    }

    private fun plan(context: Context, size: SizeF, titles: Int = Int.MAX_VALUE) =
        WidgetPlan.of(size.width, size.height, context.resources.configuration.fontScale, titles)

    /** The sizes that the widget has on the home screen, in dp: one for each way the device is held. */
    internal fun sizes(manager: AppWidgetManager, widgetId: Int): List<SizeF> {
        val options = manager.getAppWidgetOptions(widgetId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            val sizes = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                .orEmpty()
                .filter { it.width > 0 && it.height > 0 }
                .distinct()
            if (sizes.isNotEmpty()) return sizes.take(4)
        }
        val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        if (minWidth <= 0 || minHeight <= 0) return listOf(SizeF(320f, 160f))
        val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).coerceAtLeast(minWidth)
        val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).coerceAtLeast(minHeight)
        return listOf(
            SizeF(maxWidth.toFloat(), minHeight.toFloat()),
            SizeF(minWidth.toFloat(), maxHeight.toFloat()),
        ).distinct()
    }

    private class Covers(private val bitmaps: Map<Triple<Long, Float, Float>, Bitmap>) {
        fun of(entry: WidgetEntry, plan: WidgetPlan): Bitmap? =
            bitmaps[Triple(entry.mangaId, plan.coverWidth, plan.coverHeight)]
    }

    private suspend fun covers(context: Context, content: WidgetContent, sizes: List<SizeF>): Covers {
        val entries = (content as? WidgetContent.Titles)?.entries.orEmpty()
        val plans = sizes.map { plan(context, it, entries.size) }.distinct()
        val metrics = context.resources.displayMetrics

        // Android refuses a widget whose pictures take more than one and a half screens: keep well below that
        val density = metrics.density
        val pixels = plans.sumOf {
            it.coverWidth.toDouble() * it.coverHeight * density * density * minOf(it.count, entries.size)
        }
        val most = metrics.widthPixels.toDouble() * metrics.heightPixels
        val scale = density * if (pixels > most) sqrt(most / pixels).toFloat() else 1f

        val bitmaps = HashMap<Triple<Long, Float, Float>, Bitmap>()
        for (plan in plans) {
            // (the small one is all cover, and gets its corners from the launcher)
            val radius = if (plan is WidgetPlan.Small) 0f else COVER_RADIUS * scale
            val width = (plan.coverWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (plan.coverHeight * scale).roundToInt().coerceAtLeast(1)
            for (entry in entries.take(plan.count)) {
                val cover = entry.cover ?: continue
                val key = Triple(entry.mangaId, plan.coverWidth, plan.coverHeight)
                WidgetCovers.load(context, cover, width, height, radius)?.let { bitmaps[key] = it }
            }
        }
        return Covers(bitmaps)
    }

    private const val COVER_RADIUS = 12f
}
