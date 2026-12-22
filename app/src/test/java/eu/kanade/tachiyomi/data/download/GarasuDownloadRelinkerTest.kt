package eu.kanade.tachiyomi.data.download

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
class GarasuDownloadRelinkerTest {

    private fun chapter(id: Long, number: Double, url: String) =
        Chapter.create().copy(id = id, chapterNumber = number, url = url)

    private val first = chapter(1, 1.0, "/one")
    private val second = chapter(2, 2.0, "/two")
    private val secondByOthers = chapter(3, 2.0, "/two-others")
    private val half = chapter(4, 2.5, "/two-and-a-half")
    private val unnumbered = chapter(5, -1.0, "/notice")
    private val chapters = listOf(first, second, secondByOthers, half, unnumbered)

    private fun find(number: Double?, vararg links: String, linkOf: (Chapter) -> String? = { "https://site${it.url}" }) =
        GarasuDownloadRelinker.chaptersOf(number, links.toSet(), chapters, linkOf).map { it.id }

    @Test
    fun `its link says which chapter it is, also when the number is another's`() {
        find(2.0, "https://tracker/1", "https://site/two-others") shouldBe listOf(3L)
        find(1.0, "https://site/two-and-a-half") shouldBe listOf(4L)
    }

    @Test
    fun `without a link that fits, every chapter with its number`() {
        find(2.0, "https://site/gone") shouldBe listOf(2L, 3L)
        find(2.5) shouldBe listOf(4L)
        find(1.0, "https://site/gone") { null } shouldBe listOf(1L)
    }

    @Test
    fun `nothing it could be`() {
        find(7.0, "https://site/gone") shouldBe emptyList()
        find(null, "https://site/gone") shouldBe emptyList()
        find(-1.0) shouldBe emptyList()
    }

    @Test
    fun `a link all chapters share says nothing on its own`() {
        find(2.5, "https://site") { "https://site" } shouldBe listOf(4L)
        find(null, "https://site") { "https://site" } shouldBe emptyList()
    }

    @Test
    fun `names are shown without the hash`() {
        GarasuDownloadRelinker.shownName("Group_Chapter 12_a1b2c3") shouldBe "Group_Chapter 12"
        GarasuDownloadRelinker.shownName("Chapter 12.cbz") shouldBe "Chapter 12"
    }
}
// KMK <--
