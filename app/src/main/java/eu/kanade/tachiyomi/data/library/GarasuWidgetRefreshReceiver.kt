package eu.kanade.tachiyomi.data.library

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.MR

/** The New chapters widget's refresh button: checks the library for new chapters, as Updates does. */
class GarasuWidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val started = LibraryUpdateJob.startNow(context.applicationContext)
        context.toast(if (started) MR.strings.updating_library else MR.strings.update_already_running)
    }
}
