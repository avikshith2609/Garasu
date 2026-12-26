package tachiyomi.presentation.widget.garasu

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils

enum class WidgetBackground { MatchDarkMode, White, Black }

/** What a widget's settings hold, as in the settings of Samsung's own widgets. */
data class WidgetLook(
    val background: WidgetBackground = WidgetBackground.MatchDarkMode,
    /** Off leaves only the covers and the text, right on the wallpaper. */
    val visible: Boolean = true,
    /** 0 is the most see-through, [SOLID] isn't see-through at all. */
    val level: Int = DEFAULT_LEVEL,
) {
    val alpha: Int
        get() = if (visible) ALPHAS[level.coerceIn(0, SOLID)] else 0

    /** Whether the wallpaper behind the widget is blurred. */
    val blurs: Boolean
        get() = alpha in 1..254

    fun palettes(context: Context): WidgetPalettes {
        val colors = wallpaperColors(context)
        if (!visible) {
            return WidgetPalette.onWallpaper(context, wantsDarkText(colors)).let { WidgetPalettes(it, it) }
        }
        val wallpaper = colors?.let(::brightness)
        fun palette(dark: Boolean) = WidgetPalette.of(context, dark, alpha, wallpaper)
        return when (background) {
            WidgetBackground.MatchDarkMode -> WidgetPalettes(light = palette(false), dark = palette(true))
            WidgetBackground.White -> palette(false).let { WidgetPalettes(it, it) }
            WidgetBackground.Black -> palette(true).let { WidgetPalettes(it, it) }
        }
    }

    companion object {
        /**
         * One UI Home blurs the wallpaper behind a widget whose background is partly see-through (1 to 254), and
         * tints the blur with it. Its own widgets have three steps too.
         */
        private val ALPHAS = intArrayOf(38, 153, 255)
        const val SOLID = 2
        const val DEFAULT_LEVEL = 1

        private const val STORE = "garasu_widgets"

        private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

        fun load(context: Context, widgetId: Int): WidgetLook {
            val store = store(context)
            val name = store.getString("background_$widgetId", null)
            return WidgetLook(
                background = WidgetBackground.entries.find { it.name == name } ?: WidgetBackground.MatchDarkMode,
                visible = store.getBoolean("visible_$widgetId", true),
                level = store.getInt("opacity_$widgetId", oldLevel(store, widgetId)).coerceIn(0, SOLID),
            )
        }

        /** The level saved while there were four steps (until r168). */
        private fun oldLevel(store: SharedPreferences, widgetId: Int): Int =
            when (store.getInt("level_$widgetId", -1)) {
                0 -> 0
                1, 2 -> 1
                3 -> SOLID
                else -> DEFAULT_LEVEL
            }

        fun save(context: Context, widgetId: Int, look: WidgetLook) = store(context).edit {
            putString("background_$widgetId", look.background.name)
            putBoolean("visible_$widgetId", look.visible)
            putInt("opacity_$widgetId", look.level)
        }

        fun forget(context: Context, widgetIds: IntArray) = store(context).edit {
            widgetIds.forEach {
                remove("background_$it")
                remove("visible_$it")
                remove("opacity_$it")
                remove("level_$it")
            }
        }

        /** What Android knows about the wallpaper, or null if it doesn't say. */
        private fun wallpaperColors(context: Context): WallpaperColors? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
            return runCatching {
                WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            }.getOrNull()
        }

        /** How bright the wallpaper is, from 0 to 1. */
        private fun brightness(colors: WallpaperColors): Float? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
            return brightness(colors.primaryColor.toArgb())
        }

        /** Whether the names of the apps on the home screen are dark, for a bright wallpaper. */
        private fun wantsDarkText(colors: WallpaperColors?): Boolean {
            if (colors == null) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
            }
            return (brightness(colors) ?: 0f) > 0.7f
        }

        internal fun brightness(@ColorInt color: Int): Float =
            (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f
    }
}

/** The colors while the device is in light mode, and in dark mode. */
class WidgetPalettes(val light: WidgetPalette, val dark: WidgetPalette)

class WidgetPalette(
    @param:ColorInt val background: Int,
    @param:ColorInt val text: Int,
    @param:ColorInt val secondary: Int,
    /** Behind the play button, and the part of the progress bar that's still to go. */
    @param:ColorInt val button: Int,
    @param:ColorInt val accent: Int,
    /** Text right on the wallpaper gets a soft shadow, to stand out from whatever is behind it. */
    val shadow: Boolean = false,
) {
    companion object {
        /** Without a background. */
        internal fun onWallpaper(context: Context, darkText: Boolean): WidgetPalette {
            val text = if (darkText) Color.rgb(1, 1, 2) else Color.WHITE
            return WidgetPalette(
                background = Color.TRANSPARENT,
                text = text,
                secondary = ColorUtils.setAlphaComponent(text, if (darkText) 0xC0 else 0xE0),
                button = ColorUtils.setAlphaComponent(text, if (darkText) 0x26 else 0x4D),
                accent = accent(context, onDark = !darkText),
                shadow = !darkText,
            )
        }

        internal fun of(context: Context, dark: Boolean, alpha: Int, wallpaper: Float?): WidgetPalette {
            val tint = if (dark) Color.BLACK else Color.WHITE
            val background = when {
                alpha < 255 -> ColorUtils.setAlphaComponent(tint, alpha)
                dark -> Color.BLACK
                else -> Color.rgb(0xFC, 0xFC, 0xFF)
            }
            // The text goes by what's behind it: with a very see-through background that's mostly the wallpaper
            val part = alpha / 255f
            val behind = WidgetLook.brightness(tint)
            val lightText = behind * part + (wallpaper ?: behind) * (1 - part) < 0.5f
            val text = if (lightText) Color.WHITE else Color.rgb(1, 1, 2)
            return WidgetPalette(
                background = background,
                text = text,
                secondary = ColorUtils.setAlphaComponent(text, if (lightText) 0xB8 else 0x9E),
                button = ColorUtils.setAlphaComponent(text, if (lightText) 0x33 else 0x1A),
                accent = accent(context, lightText),
            )
        }

        /** The device's own color palette, or Samsung's blue where there's none. */
        private fun accent(context: Context, onDark: Boolean): Int {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val color = if (onDark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
                return ContextCompat.getColor(context, color)
            }
            return if (onDark) Color.rgb(0x4D, 0xA2, 0xFF) else Color.rgb(0x03, 0x81, 0xFE)
        }
    }
}
