package tachiyomi.presentation.widget.garasu

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * How a widget of a given size is laid out. Sizes are in dp. The covers are drawn at exactly the size that the
 * layout gives them.
 */
sealed interface WidgetPlan {
    val coverWidth: Float
    val coverHeight: Float

    /** How many titles are shown. */
    val count: Int

    /** One row high: a cover, its title and the chapter, next to each other as often as it fits. */
    data class Strip(
        override val coverWidth: Float,
        override val coverHeight: Float,
        val columns: Int,
        val button: Boolean,
    ) : WidgetPlan {
        override val count = columns
    }

    /** Small and square: the cover fills the widget, with the title over it. */
    data class Small(override val coverWidth: Float, override val coverHeight: Float) : WidgetPlan {
        override val count = 1
    }

    /** The latest title large, and the covers of the ones before it where there's room. */
    data class Hero(
        override val coverWidth: Float,
        override val coverHeight: Float,
        val more: Int,
        val label: Boolean,
        val titleLines: Int,
    ) : WidgetPlan {
        override val count = 1 + more
    }

    /** A heading over rows of covers with their titles. */
    data class Grid(
        override val coverWidth: Float,
        override val coverHeight: Float,
        val rows: Int,
        val columns: Int,
    ) : WidgetPlan {
        override val count = rows * columns
    }

    companion object {
        /** Width of a cover, as part of its height. */
        private const val COVER = 1f / 1.5f

        // These match the layouts (garasu_widget_*.xml)
        private const val STRIP_PADDING = 10f
        private const val STRIP_ITEM = 250f
        private const val HERO_PADDING = 16f
        private const val HERO_TEXT = 220f
        private const val HERO_TEXT_GAP = 14f
        private const val HERO_LEAST_TEXT = 150f
        private const val HERO_GAP = 10f
        private const val GRID_SIDE = 16f
        private const val GRID_TOP = 48f
        private const val GRID_BOTTOM = 14f
        private const val GRID_GAP = 10f
        private const val GRID_ROW_GAP = 10f

        /** The two lines under a cover in the grid, with normal text size. */
        private const val GRID_TEXT = 42f
        private const val MOST = 30

        fun of(width: Float, height: Float, fontScale: Float = 1f): WidgetPlan {
            if (height < 120f) {
                val coverHeight = (height - 2 * STRIP_PADDING).coerceAtLeast(24f)
                val columns = floor((width - STRIP_PADDING) / STRIP_ITEM).toInt().coerceIn(1, 6)
                return Strip(coverHeight * COVER, coverHeight, columns, button = columns == 1 && width >= 220f)
            }
            if (width < 200f) return Small(width, height)
            if (height < 230f) {
                val coverHeight = height - 2 * HERO_PADDING
                val coverWidth = coverHeight * COVER
                if (width - 2 * HERO_PADDING - coverWidth - HERO_TEXT_GAP < HERO_LEAST_TEXT) return Small(width, height)
                val left = width - 2 * HERO_PADDING - coverWidth - HERO_TEXT * fontScale.coerceAtLeast(1f)
                val more = floor(left / (coverWidth + HERO_GAP)).toInt().coerceIn(0, 8)
                return Hero(
                    coverWidth = coverWidth,
                    coverHeight = coverHeight,
                    more = more,
                    label = coverHeight >= 118f * fontScale,
                    titleLines = if (coverHeight >= 138f * fontScale) 2 else 1,
                )
            }
            return grid(width - 2 * GRID_SIDE, height - GRID_TOP - GRID_BOTTOM, GRID_TEXT * fontScale)
        }

        /** The rows and columns whose covers come closest to a cover's shape, and to a comfortable size. */
        private fun grid(width: Float, height: Float, text: Float): Grid {
            var best: Grid? = null
            var bestScore = Float.MAX_VALUE
            for (rows in 1..6) {
                val coverHeight = (height - (rows - 1) * GRID_ROW_GAP) / rows - text
                if (rows > 1 && coverHeight < 90f) break
                val columns = ((width + GRID_GAP) / (coverHeight * COVER + GRID_GAP)).roundToInt()
                    .coerceIn(2, (MOST / rows).coerceAtMost(12))
                val coverWidth = (width - (columns - 1) * GRID_GAP) / columns
                val score = abs(coverHeight / coverWidth - 1f / COVER) * 1.5f + abs(coverHeight - 150f) / 100f
                if (score < bestScore) {
                    bestScore = score
                    best = Grid(coverWidth, coverHeight.coerceAtLeast(40f), rows, columns)
                }
            }
            return best!!
        }
    }
}
