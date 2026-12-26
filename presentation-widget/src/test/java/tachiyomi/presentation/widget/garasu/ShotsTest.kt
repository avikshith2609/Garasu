package tachiyomi.presentation.widget.garasu

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Looper
import android.util.SizeF
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.graphics.createBitmap
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tachiyomi.presentation.widget.R
import java.io.File
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class ShotsTest {

    private val out = File("build/shots").apply { mkdirs() }

    private val titles = listOf(
        "Harbor of Glass", "Lantern Street", "Far Ridge", "Red Leaf", "The Cartographer Who Stayed Behind",
        "Salt & Iron", "Nine Quiet Winters", "Paper Tigers of the Lower Ward",
    )

    private fun entries(kind: WidgetKind, count: Int) = List(count) { i ->
        val reading = kind == WidgetKind.ContinueReading
        WidgetEntry(
            mangaId = i.toLong(),
            chapterId = if (reading) i.toLong() else null,
            title = titles[i % titles.size],
            line = if (reading) "Chapter ${12 + i * 7} · page ${3 + i}" else if (i % 3 == 0) "3 new chapters" else "Chapter ${40 + i}",
            shortLine = if (reading) "Chapter ${12 + i * 7}" else if (i % 3 == 0) "3 new" else "Chapter ${40 + i}",
            detail = if (reading) "34 of 120 read" else if (i % 3 == 0) "Chapter 43: What the tide kept" else null,
            progress = if (reading) 0.28f else null,
            cover = null,
        )
    }

    private fun sample(context: Context, index: Int, w: Int, h: Int, r: Float): Bitmap {
        val id = listOf(
            R.drawable.garasu_widget_sample_1, R.drawable.garasu_widget_sample_2,
            R.drawable.garasu_widget_sample_3, R.drawable.garasu_widget_sample_4,
        )[index % 4]
        val big = createBitmap(400, 600)
        val c = Canvas(big)
        context.getDrawable(id)!!.apply { setBounds(-20, -30, 420, 630) }.draw(c)
        return WidgetCovers.round(big, w, h, r)
    }

    private fun wallpaper(w: Int, h: Int, dark: Boolean): Bitmap {
        val b = createBitmap(w, h)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = if (dark) {
            LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(12, 20, 48), Color.rgb(88, 34, 92), Shader.TileMode.CLAMP)
        } else {
            LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(120, 180, 220), Color.rgb(240, 190, 170), Shader.TileMode.CLAMP)
        }
        c.drawPaint(p)
        p.shader = null
        val r = java.util.Random(5)
        repeat(26) {
            p.color = Color.HSVToColor(if (dark) 110 else 150, floatArrayOf(r.nextFloat() * 360, 0.6f, if (dark) 0.7f else 0.95f))
            c.drawCircle(r.nextFloat() * w, r.nextFloat() * h, 30f + r.nextFloat() * w * 0.09f, p)
        }
        return b
    }

    /** What One UI Home does: the wallpaper behind the widget, blurred, under the widget, with rounded corners. */
    private fun home(view: View, w: Int, h: Int, density: Float, dark: Boolean, seeThrough: Boolean): Bitmap {
        val m = (24 * density).roundToInt()
        val wall = wallpaper(w + 2 * m, h + 2 * m, dark)
        val result = wall.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(result)
        val path = Path().apply {
            addRoundRect(RectF(m.toFloat(), m.toFloat(), (m + w).toFloat(), (m + h).toFloat()), 26 * density, 26 * density, Path.Direction.CW)
        }
        c.save()
        c.clipPath(path)
        if (seeThrough) {
            var small = wall
            repeat(5) { small = Bitmap.createScaledBitmap(small, maxOf(1, small.width / 2), maxOf(1, small.height / 2), true) }
            repeat(5) { small = Bitmap.createScaledBitmap(small, small.width * 2, small.height * 2, true) }
            c.drawBitmap(small, null, RectF(0f, 0f, result.width.toFloat(), result.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        c.translate(m.toFloat(), m.toFloat())
        view.draw(c)
        c.restore()
        return result
    }

    private fun save(bitmap: Bitmap, name: String) =
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun shot(name: String, kind: WidgetKind, w: Float, h: Float, look: WidgetLook, dark: Boolean, content: WidgetContent? = null, scale: Float = 1f) {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val density = context.resources.displayMetrics.density
        val shown = (content as? WidgetContent.Titles)?.entries?.size ?: Int.MAX_VALUE
        val plan = WidgetPlan.of(w, h, context.resources.configuration.fontScale, shown)
        val views = WidgetViews(context, kind, look.palettes(context)) { entry, p ->
            sample(
                context, entry.mangaId.toInt(), (p.coverWidth * density).roundToInt(), (p.coverHeight * density).roundToInt(),
                if (p is WidgetPlan.Small) 0f else 12 * density,
            )
        }.build(content ?: WidgetContent.Titles(entries(kind, plan.count)), SizeF(w, h))
        val pw = (w * density).roundToInt()
        val ph = (h * density).roundToInt()
        val host = FrameLayout(context)
        val view = views.apply(context, host)
        host.addView(view, FrameLayout.LayoutParams(pw, ph))
        host.measure(MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ph, MeasureSpec.EXACTLY))
        host.layout(0, 0, pw, ph)
        println("SHOT $name ${w}x$h $plan bitmaps=${views.estimateMemoryUsage()}")
        save(home(host, pw, ph, density, dark, look.blurs), name)
    }

    private fun android.widget.RemoteViews.estimateMemoryUsage(): Any? = runCatching {
        javaClass.getMethod("estimateMemoryUsage").invoke(this)
    }.getOrNull()

    private val auto = WidgetLook()

    @Test
    @Config(qualifiers = "w1973dp-h1232dp-notnight-hdpi")
    fun tabletLight() {
        for ((n, s) in mapOf("4x2" to (1000f to 380f), "4x1" to (1000f to 180f), "2x2" to (490f to 380f), "2x1" to (490f to 180f), "1x1" to (235f to 180f))) {
            shot("tablet_light_continue_$n", WidgetKind.ContinueReading, s.first, s.second, auto, false)
        }
        shot("tablet_light_new_4x2", WidgetKind.NewChapters, 1000f, 380f, auto, false)
        shot("tablet_light_continue_4x3", WidgetKind.ContinueReading, 1000f, 580f, auto, false)
        shot("bare_light_2x1", WidgetKind.ContinueReading, 490f, 180f, WidgetLook(visible = false), false)
        shot("tablet_light_new_2x1", WidgetKind.NewChapters, 490f, 180f, auto, false)
    }

    @Test
    @Config(qualifiers = "w1973dp-h1232dp-night-hdpi")
    fun tabletDark() {
        for ((n, s) in mapOf("4x2" to (1000f to 380f), "4x1" to (1000f to 180f), "2x2" to (490f to 380f), "2x1" to (490f to 180f))) {
            shot("tablet_dark_continue_$n", WidgetKind.ContinueReading, s.first, s.second, auto, true)
        }
        shot("tablet_dark_new_4x2", WidgetKind.NewChapters, 1000f, 380f, auto, true)
        for (level in 0..2) {
            shot("tablet_dark_level$level", WidgetKind.ContinueReading, 490f, 180f, WidgetLook(level = level), true)
        }
        shot("tablet_dark_white", WidgetKind.ContinueReading, 490f, 180f, WidgetLook(WidgetBackground.White), true)
        shot("tablet_dark_white0", WidgetKind.ContinueReading, 490f, 180f, WidgetLook(WidgetBackground.White, level = 0), true)
        val bare = WidgetLook(visible = false)
        shot("bare_4x2", WidgetKind.ContinueReading, 1000f, 380f, bare, true)
        shot("bare_new_4x2", WidgetKind.NewChapters, 1000f, 380f, bare, true)
        shot("bare_4x1", WidgetKind.ContinueReading, 1000f, 180f, bare, true)
        shot("bare_2x1", WidgetKind.ContinueReading, 490f, 180f, bare, true)
        shot("bare_1x1", WidgetKind.ContinueReading, 235f, 180f, bare, true)
        shot("bare_strip", WidgetKind.ContinueReading, 490f, 84f, bare, true)
        shot("bare_empty", WidgetKind.ContinueReading, 490f, 180f, bare, true, WidgetContent.Titles(emptyList()))
        shot("tablet_dark_locked", WidgetKind.ContinueReading, 490f, 180f, auto, true, WidgetContent.Locked)
        shot("tablet_dark_few", WidgetKind.ContinueReading, 1000f, 380f, auto, true, WidgetContent.Titles(entries(WidgetKind.ContinueReading, 3)))
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-notnight-xxhdpi")
    fun phone() {
        shot("phone_strip", WidgetKind.ContinueReading, 372f, 84f, auto, false)
        shot("phone_new_strip", WidgetKind.NewChapters, 180f, 84f, auto, false)
        shot("phone_small", WidgetKind.ContinueReading, 176f, 176f, auto, false)
        shot("phone_hero", WidgetKind.ContinueReading, 372f, 176f, auto, false)
        shot("phone_new_hero", WidgetKind.NewChapters, 372f, 176f, auto, false)
        shot("phone_continue_grid", WidgetKind.ContinueReading, 372f, 370f, auto, false)
        shot("phone_grid", WidgetKind.NewChapters, 372f, 370f, auto, false)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-notnight-xhdpi")
    fun previews() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val d = context.resources.displayMetrics.density
        for ((name, layout, w, h) in listOf(
            Quad("pick_continue_large", R.layout.garasu_widget_preview_continue_large, 372, 200),
            Quad("pick_continue_square", R.layout.garasu_widget_preview_continue_square, 176, 176),
            Quad("pick_continue_strip", R.layout.garasu_widget_preview_continue_strip, 372, 84),
            Quad("pick_new_large", R.layout.garasu_widget_preview_new_large, 372, 200),
            Quad("pick_new_strip", R.layout.garasu_widget_preview_new_strip, 176, 84),
        )) {
            val host = FrameLayout(context)
            val view = LayoutInflater.from(context).inflate(layout, host, false)
            val pw = (w * d).roundToInt()
            val ph = (h * d).roundToInt()
            host.addView(view, FrameLayout.LayoutParams(pw, ph))
            host.measure(MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ph, MeasureSpec.EXACTLY))
            host.layout(0, 0, pw, ph)
            save(home(host, pw, ph, d, false, true), name)
        }
    }

    private data class Quad(val name: String, val layout: Int, val w: Int, val h: Int)

    private fun settings(name: String, dark: Boolean, look: WidgetLook) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density
        val size = SizeF(490f, 180f)
        val views = WidgetViews(activity, WidgetKind.ContinueReading, look.palettes(activity)) { entry, p ->
            sample(activity, entry.mangaId.toInt(), (p.coverWidth * density).roundToInt(), (p.coverHeight * density).roundToInt(), 12 * density)
        }.build(WidgetContent.Titles(entries(WidgetKind.ContinueReading, 4)), size)
        activity.window.setBackgroundDrawable(null)
        activity.setContent {
            WidgetSettingsScreen(look, {}, size, views, {}, {})
        }
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.window.decorView
        val bitmap = wallpaper(root.width, root.height, dark)
        root.draw(Canvas(bitmap))
        save(bitmap, name)
    }

    @Test
    @Config(qualifiers = "w985dp-h1578dp-night-300dpi")
    fun settingsTabletOn() = settings("settings_tablet_on", true, WidgetLook(level = 2))

    @Test
    @Config(qualifiers = "w985dp-h1578dp-night-300dpi")
    fun settingsTabletOff() = settings("settings_tablet_off", true, WidgetLook(visible = false))

    @Test
    @Config(qualifiers = "w411dp-h914dp-notnight-xhdpi")
    fun settingsPhone() = settings("settings_phone", false, auto)

    @Test
    @Config(qualifiers = "w1232dp-h1973dp-notnight-hdpi")
    fun settingsLight() = settings("settings_light", false, auto)

    @Test
    @Config(qualifiers = "w1973dp-h1232dp-night-hdpi")
    fun settingsDark() = settings("settings_dark", true, WidgetLook(visible = false))
}
