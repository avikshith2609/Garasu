package tachiyomi.presentation.widget.garasu

import io.kotest.matchers.floats.shouldBeBetween
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class WidgetPlanTest {

    @Test
    fun `every size gets covers that fit it`() {
        for (width in 60..2000 step 20) {
            for (height in 40..1400 step 20) {
                for (fontScale in listOf(1f, 1.3f, 2f)) {
                    val plan = WidgetPlan.of(width.toFloat(), height.toFloat(), fontScale)
                    plan.count shouldBeInRange 1..30
                    plan.coverHeight.shouldBeBetween(24f, maxOf(height.toFloat(), 40f), 0f)
                    if (plan is WidgetPlan.Grid) {
                        val rowWidth = plan.columns * plan.coverWidth + (plan.columns - 1) * 10
                        rowWidth.shouldBeBetween(0f, width - 31f, 0f)
                    }
                    if (plan is WidgetPlan.Hero) {
                        val covers = plan.count * (plan.coverWidth + 10)
                        covers.shouldBeBetween(0f, width - 32f - 100f, 0f)
                    }
                }
            }
        }
    }

    @Test
    fun `the shape decides the layout`() {
        WidgetPlan.of(320f, 80f) shouldBe WidgetPlan.Strip(40f, 60f, columns = 1, button = true)
        WidgetPlan.of(160f, 160f).shouldBeInstanceOf<WidgetPlan.Small>()
        WidgetPlan.of(340f, 170f).shouldBeInstanceOf<WidgetPlan.Hero>()
        // A tablet, 4 by 2
        val grid = WidgetPlan.of(1000f, 380f).shouldBeInstanceOf<WidgetPlan.Grid>()
        grid.count shouldBe 5
        (grid.coverHeight / grid.coverWidth).shouldBeBetween(1.2f, 1.7f, 0f)
    }

    @Test
    fun `a few titles are all shown`() {
        for (titles in 1..4) {
            for (width in 400..1600 step 40) {
                for (height in 240..900 step 20) {
                    val plan = WidgetPlan.of(width.toFloat(), height.toFloat(), titles = titles)
                    (plan.count >= titles) shouldBe true
                }
            }
        }
        WidgetPlan.of(1000f, 80f, titles = 1).count shouldBe 1
        WidgetPlan.of(1000f, 180f, titles = 2).count shouldBe 2
    }
}
