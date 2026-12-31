package eu.kanade.tachiyomi.data.notification

import android.content.Context
import eu.kanade.tachiyomi.util.system.notificationManager

/**
 * Garasu: the notifications about new chapters go away once Updates is opened, and with them the number on the
 * app's icon, which the phone takes from them. While Updates is on screen no new ones are posted.
 */
object NewChapterNotifications {

    private var onScreen = false
    private var timesShown = 0

    /** Updates came on screen: [dismiss] what is there. */
    fun onUpdatesShown(dismiss: () -> Unit) = synchronized(this) {
        onScreen = true
        timesShown++
        dismiss()
    }

    fun onUpdatesHidden() = synchronized(this) {
        onScreen = false
    }

    /** To hand to [post], taken once the new chapters are known. */
    fun now(): Int = synchronized(this) { timesShown }

    /** Runs [post], unless Updates is on screen or has been since [since]. Returns whether it did. */
    fun post(since: Int, post: () -> Unit): Boolean = synchronized(this) {
        val unseen = !onScreen && timesShown == since
        if (unseen) post()
        unseen
    }

    fun dismiss(context: Context) {
        val manager = context.notificationManager
        manager.activeNotifications
            .filter { it.notification.group == Notifications.GROUP_NEW_CHAPTERS }
            .forEach { manager.cancel(it.tag, it.id) }
        manager.cancel(Notifications.ID_NEW_CHAPTERS)
    }
}
