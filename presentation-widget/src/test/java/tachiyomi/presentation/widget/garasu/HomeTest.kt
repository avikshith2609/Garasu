package tachiyomi.presentation.widget.garasu

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.util.SizeF
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.createBitmap
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.presentation.widget.R
import tachiyomi.presentation.widget.UpdatesGridGlanceReceiver
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.File
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w1973dp-h1232dp-night-hdpi")
class HomeTest {

    private val context = RuntimeEnvironment.getApplication()
    private val manager = AppWidgetManager.getInstance(context)
    private companion object { @Volatile var locked = false }

    @Before
    fun setup() {
        locked = false
        Injekt.addSingleton(mockk<GetCustomMangaInfo>().also { info -> every { info.get(any()) } returns null })
        val cover = MangaCover(1, 1, true, null, 0)
        Injekt.addSingleton(
            mockk<GetHistory> {
                every { subscribe(any(), any(), any(), any()) } returns flowOf(
                    List(9) { HistoryWithRelations(it.toLong(), 100L + it, it.toLong(), "Title $it", 12.0, false, 7, 120, 34, Date(), 0, cover) },
                )
            },
        )
        Injekt.addSingleton(
            mockk<GetNextChapters> {
                coEvery { await(any(), any<Long>(), any()) } answers {
                    val manga = firstArg<Long>()
                    if (manga == 1L) emptyList() else listOf(Chapter.create().copy(id = 100 + manga, mangaId = manga, chapterNumber = 12.5, lastPageRead = manga))
                }
            },
        )
        Injekt.addSingleton(
            mockk<GetUpdates> {
                coEvery { await(any(), any()) } returns List(6) {
                    UpdatesWithRelations((it / 3).toLong(), "New ${it / 3}", it.toLong(), "Chapter ${40 - it}", null, "u$it", false, false, 0, 1, 0, cover)
                }
            },
        )
        val lock = mockk<tachiyomi.core.common.preference.Preference<Boolean>>()
        every { lock.get() } answers { locked }
        Injekt.addSingleton(mockk<SecurityPreferences>().also { every { it.useAuthenticator } returns lock })
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> if (view.visibility == View.VISIBLE) listOf(view.text.toString()) else emptyList()
        is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun draw(view: View, name: String, w: Int = 735, h: Int = 270) {
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val b = createBitmap(w, h)
        Canvas(b).apply { drawColor(0xFF335577.toInt()) }.let(view::draw)
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun options(id: Int) = manager.updateAppWidgetOptions(
        id,
        Bundle().apply {
            putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(490f, 180f), SizeF(300f, 380f)))
        },
    )

    @Test
    fun `both widgets are drawn and open the right thing`() = runBlocking {
        val shadow = shadowOf(manager)
        val reading = shadow.createWidget(ContinueReadingWidgetReceiver::class.java, R.layout.garasu_widget_message)
        val new = shadow.createWidget(UpdatesGridGlanceReceiver::class.java, R.layout.garasu_widget_message)
        options(reading)
        options(new)
        GarasuWidgets.update(context, WidgetKind.ContinueReading, intArrayOf(reading))
        GarasuWidgets.update(context, WidgetKind.NewChapters, intArrayOf(new))
        val readingView = shadow.getViewFor(reading)
        println("TEXTS reading ${texts(readingView)}")
        println("TEXTS new ${texts(shadow.getViewFor(new))}")
        draw(readingView, "home_reading")
        draw(shadow.getViewFor(new), "home_new")
        // The title with nothing left to read is skipped
        assertFalse(texts(readingView).any { it == "Title 1" })
        assertTrue(texts(readingView).any { it.startsWith("Chapter 12.5") })

        val item = readingView.findViewById<View>(R.id.garasu_widget_item)
        item.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val opened = shadowOf(context).nextStartedActivity
        println("OPENED $opened ${opened?.extras?.keySet()?.associateWith { opened.extras!!.get(it) }}")
        assertEquals("eu.kanade.tachiyomi.ui.reader.ReaderActivity", opened.component!!.className)
        assertEquals(opened.getLongExtra("manga", -1) + 100, opened.getLongExtra("chapter", -1))
    }

    @Test
    fun `looks are kept, also those saved with four steps`() {
        val old = context.getSharedPreferences("garasu_widgets", 0)
        for ((from, to) in listOf(0 to 0, 1 to 1, 2 to 1, 3 to 2)) {
            old.edit().clear().putString("background_7", "White").putInt("level_7", from).commit()
            assertEquals(WidgetLook(WidgetBackground.White, visible = true, level = to), WidgetLook.load(context, 7))
        }
        val look = WidgetLook(WidgetBackground.Black, visible = false, level = 0)
        WidgetLook.save(context, 7, look)
        assertEquals(look, WidgetLook.load(context, 7))
        assertEquals(0, look.palettes(context).dark.background)
        WidgetLook.forget(context, intArrayOf(7))
        assertEquals(WidgetLook(), WidgetLook.load(context, 7))
    }

    @Test
    fun `app lock hides everything`() = runBlocking {
        locked = true
        val shadow = shadowOf(manager)
        val id = shadow.createWidget(ContinueReadingWidgetReceiver::class.java, R.layout.garasu_widget_message)
        options(id)
        GarasuWidgets.update(context, WidgetKind.ContinueReading, intArrayOf(id))
        val lockedTexts = texts(shadow.getViewFor(id))
        locked = false
        GarasuWidgets.update(context, WidgetKind.ContinueReading, intArrayOf(id))
        println("TEXTS unlocked ${texts(shadow.getViewFor(id))}")
        assertEquals(listOf("Hidden while app lock is on"), lockedTexts)
        assertTrue(texts(shadow.getViewFor(id)).size > 1)
    }

    private fun unused(shadow: org.robolectric.shadows.ShadowAppWidgetManager, id: Int) {
        println("TEXTS locked ${texts(shadow.getViewFor(id))}")
        assertEquals(1, texts(shadow.getViewFor(id)).size)
    }

    @Test
    fun `settings open for one of ours only`() {
        val shadow = shadowOf(manager)
        val id = shadow.createWidget(ContinueReadingWidgetReceiver::class.java, R.layout.garasu_widget_message)
        shadow.addBoundWidget(
            id,
            android.appwidget.AppWidgetProviderInfo().apply {
                provider = android.content.ComponentName(context, ContinueReadingWidgetReceiver::class.java)
            },
        )
        val intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        println("INFO ${manager.getAppWidgetInfo(id)?.provider}")
        val activity = Robolectric.buildActivity(WidgetSettingsActivity::class.java, intent).setup().get()
        Thread.sleep(1500)
        shadowOf(Looper.getMainLooper()).idle()
        println("SETTINGS finishing=${activity.isFinishing}")
        assertFalse(activity.isFinishing)
        if (!activity.isFinishing) draw(activity.window.decorView, "home_settings", 1848, 1300)
        val other = Robolectric.buildActivity(WidgetSettingsActivity::class.java, Intent()).setup().get()
        assertTrue(other.isFinishing)
    }

    @Test
    fun `Samsung's attributes are in the built info`() {
        for (xml in listOf(R.xml.garasu_widget_continue_info, R.xml.garasu_widget_new_info)) {
            val parser = context.resources.getXml(xml)
            while (parser.name != "appwidget-provider") parser.next()
            val found = (0 until parser.attributeCount).associate {
                parser.getAttributeNamespace(it).substringAfterLast('/') + ":" + parser.getAttributeName(it) to parser.getAttributeValue(it)
            }
            println("ATTRS $found")
            assertTrue(found.keys.any { it.endsWith(":widgetStyle") })
            assertTrue(found.keys.any { it.endsWith(":widgetSize") })
        }
    }
}
