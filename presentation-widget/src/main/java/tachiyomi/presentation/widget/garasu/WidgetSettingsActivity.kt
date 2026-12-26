package tachiyomi.presentation.widget.garasu

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Outline
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A widget's settings, laid out like those of Samsung's own widgets: the widget over the wallpaper, and below it
 * whether it has a background, how see-through that is, and its color. The home screen opens it (hold the widget, then
 * Settings).
 */
class WidgetSettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // (when the home screen opens it for a new widget: leaving it doesn't add the widget)
        setResult(RESULT_CANCELED)

        val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        )
        val manager = AppWidgetManager.getInstance(this)
        // (only Garasu's own widgets have an info here)
        val info = manager?.getAppWidgetInfo(widgetId)?.takeIf { it.provider.packageName == packageName }
        if (info == null) {
            finish()
            return
        }
        val kind = if (info.provider.className == ContinueReadingWidgetReceiver::class.java.name) {
            WidgetKind.ContinueReading
        } else {
            WidgetKind.NewChapters
        }
        val sizes = GarasuWidgets.sizes(manager, widgetId)
        val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val size = if (sideways) sizes.maxBy { it.width } else sizes.minBy { it.width }

        setContent {
            var look by rememberSaveable(stateSaver = LookSaver) {
                mutableStateOf(WidgetLook.load(this, widgetId))
            }
            val draw by produceState<((WidgetLook) -> RemoteViews)?>(null) {
                value = GarasuWidgets.preview(this@WidgetSettingsActivity, kind, size)
            }
            WidgetSettingsScreen(
                look = look,
                onChange = { look = it },
                size = size,
                views = draw?.invoke(look),
                onCancel = ::finish,
                onSave = { save(widgetId, kind, look) },
            )
        }
    }

    private fun save(widgetId: Int, kind: WidgetKind, look: WidgetLook) {
        WidgetLook.save(this, widgetId, look)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        lifecycleScope.launch {
            GarasuWidgets.update(applicationContext, kind, intArrayOf(widgetId))
            finish()
        }
    }

    private companion object {
        val LookSaver = listSaver<WidgetLook, Any>(
            save = { listOf(it.background.name, it.visible, it.level) },
            restore = { WidgetLook(WidgetBackground.valueOf(it[0] as String), it[1] as Boolean, it[2] as Int) },
        )
    }
}

/** Shows a widget as the home screen would, made smaller if it doesn't fit. Taps don't reach it. */
@SuppressLint("ViewConstructor")
internal class WidgetPreviewView(context: Context, private val size: SizeF) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val widgetWidth = (size.width * density).roundToInt()
    private val widgetHeight = (size.height * density).roundToInt()
    private val radius = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        resources.getDimension(android.R.dimen.system_app_widget_background_radius)
    } else {
        24 * density
    }
    private val blur = View(context)
    private val holder = FrameLayout(context).apply {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }

    init {
        addView(blur, LayoutParams(widgetWidth, widgetHeight))
        addView(holder, LayoutParams(widgetWidth, widgetHeight))
    }

    fun show(views: RemoteViews?, blurred: Boolean) {
        holder.removeAllViews()
        if (views != null) {
            holder.addView(
                views.apply(context, holder),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        SamsungBlur.set(blur, if (blurred && views != null) radius else null)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = IntSize(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        listOf(blur, holder).forEach {
            it.measure(
                MeasureSpec.makeMeasureSpec(widgetWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(widgetHeight, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(room.width, room.height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        val scale = min(1f, min(width / widgetWidth.toFloat(), height / widgetHeight.toFloat()))
        listOf(blur, holder).forEach {
            val x = (width - widgetWidth) / 2
            val y = (height - widgetHeight) / 2
            it.layout(x, y, x + widgetWidth, y + widgetHeight)
            it.pivotX = widgetWidth / 2f
            it.pivotY = widgetHeight / 2f
            it.scaleX = scale
            it.scaleY = scale
        }
    }
}

/**
 * One UI's own blur of what's behind a window, here for the preview only (on the home screen, One UI Home blurs the
 * wallpaper itself). It isn't part of Android, so it's looked up by name; without it the preview isn't blurred.
 */
private object SamsungBlur {
    private const val WINDOW_MODE = 0
    private const val RADIUS = 120

    fun set(view: View, cornerRadius: Float?) {
        runCatching {
            val info = Class.forName("android.view.SemBlurInfo")
            val set = View::class.java.getMethod("semSetBlurInfo", info)
            if (cornerRadius == null) {
                set.invoke(view, null)
                return
            }
            val int = Int::class.javaPrimitiveType
            val type = Class.forName("android.view.SemBlurInfo\$Builder")
            val builder = type.getConstructor(int).newInstance(WINDOW_MODE)
            type.getMethod("setRadius", int).invoke(builder, RADIUS)
            type.getMethod("setBackgroundCornerRadius", Float::class.javaPrimitiveType).invoke(builder, cornerRadius)
            set.invoke(view, type.getMethod("build").invoke(builder))
        }
    }
}
