package eu.kanade.tachiyomi.ui.main

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class GarasuWhatsNewTest {

    @Test
    fun `bullets with their continuation lines, titles from the bold part`() {
        val notes = GarasuWhatsNew.parse(
            """
            ### What's new

            - **Upscaled badges:** chapters say whether they're upscaled,
              in the **Downloads** tab too.
            - **Fixed: soft pages.** Pages were kept.
            - A note without a title
            Not a bullet
              (indented, but after a line that isn't one)
            """.trimIndent(),
        )
        notes shouldBe listOf(
            GarasuWhatsNew.Note(
                "Upscaled badges",
                "chapters say whether they're upscaled, in the **Downloads** tab too.",
            ),
            GarasuWhatsNew.Note("Fixed: soft pages", "Pages were kept."),
            GarasuWhatsNew.Note(null, "A note without a title"),
        )
        notes[0].key shouldBe "upscaled badges"
    }
}
// KMK <--
