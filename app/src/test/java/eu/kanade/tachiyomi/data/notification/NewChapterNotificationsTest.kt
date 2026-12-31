package eu.kanade.tachiyomi.data.notification

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class NewChapterNotificationsTest {

    private var posted = 0
    private var dismissed = 0

    private fun open() = NewChapterNotifications.onUpdatesShown { dismissed++ }

    private fun post(since: Int) = NewChapterNotifications.post(since) { posted++ }

    @AfterEach
    fun leave() = NewChapterNotifications.onUpdatesHidden()

    @Test
    fun `new chapters are announced while Updates is not open`() {
        post(NewChapterNotifications.now()) shouldBe true
        posted shouldBe 1
    }

    @Test
    fun `opening Updates removes what is there`() {
        open()
        dismissed shouldBe 1
    }

    @Test
    fun `nothing is announced while Updates is open`() {
        open()
        post(NewChapterNotifications.now()) shouldBe false
        posted shouldBe 0
    }

    @Test
    fun `nothing is announced late that Updates has shown since`() {
        val now = NewChapterNotifications.now()
        open()
        leave()
        post(now)
        posted shouldBe 0
    }

    @Test
    fun `chapters found after leaving Updates are announced`() {
        open()
        leave()
        post(NewChapterNotifications.now())
        posted shouldBe 1
    }
}
