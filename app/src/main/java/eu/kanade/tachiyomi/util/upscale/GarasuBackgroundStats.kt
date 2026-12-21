package eu.kanade.tachiyomi.util.upscale

import android.app.Application
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import uy.kohesive.injekt.injectLazy

// KMK -->
/**
 * Garasu: how downloads and upscaling fare outside the app, for Settings → Downloads: how long a download's page
 * takes to upscale with the app open and outside it (the last [KEEP] of each), and the last time Android stopped
 * the downloads or the upscaling outside the app, and why.
 */
object GarasuBackgroundStats {

    private const val PREFS = "garasu_background"
    private const val KEEP = 30
    private const val STOP_WHAT = "stop_what"
    private const val STOP_WHY = "stop_why"
    private const val STOP_AT = "stop_at"

    private val context: Application by injectLazy()

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val mutableChanges = MutableStateFlow(0L)

    /** Bumped whenever something is recorded. */
    val changes: StateFlow<Long> = mutableChanges.asStateFlow()

    /** Whether the app is on screen. */
    fun isAppOpen(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun key(appOpen: Boolean) = if (appOpen) "open" else "away"

    /** A download's page took [millis] to upscale, all of it with the app open ([appOpen]) or all outside it. */
    @Synchronized
    fun recordPage(millis: Long, appOpen: Boolean) {
        val times = times(appOpen) + millis
        prefs().edit().putString(key(appOpen), times.takeLast(KEEP).joinToString(",")).apply()
        mutableChanges.update { it + 1 }
    }

    private fun times(appOpen: Boolean): List<Long> =
        prefs().getString(key(appOpen), null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()

    /** The average time a download's page took to upscale, in ms, with the app open or outside it, or null. */
    fun averageMillis(appOpen: Boolean): Long? = times(appOpen).takeIf { it.isNotEmpty() }?.average()?.toLong()

    enum class What { Downloads, Upscaling }

    enum class Why {
        /** Android's daily limit on work outside the app (Android 15 and up: 6 hours a day for each kind). */
        TimeLimit,

        /** Battery restrictions on the app (optimisation, standby buckets, restricted). */
        Battery,

        /** It wasn't let run in the foreground (a notification) at all, so it can be frozen any moment. */
        NotAllowed,
        Other,
    }

    data class Stop(val what: What, val why: Why, val at: Long)

    /**
     * [what] was stopped by Android with WorkManager's [reason] (WorkInfo.STOP_REASON_*); stops the app asked for
     * aren't recorded.
     */
    fun recordStop(what: What, reason: Int) {
        val why = when (reason) {
            WorkInfo.STOP_REASON_NOT_STOPPED,
            WorkInfo.STOP_REASON_CANCELLED_BY_APP,
            WorkInfo.STOP_REASON_USER,
            -> return
            WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> Why.TimeLimit
            WorkInfo.STOP_REASON_QUOTA,
            WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION,
            WorkInfo.STOP_REASON_APP_STANDBY,
            WorkInfo.STOP_REASON_DEVICE_STATE,
            -> Why.Battery
            else -> Why.Other
        }
        record(what, why)
    }

    /** [what] wasn't let run in the foreground. */
    fun recordNotAllowed(what: What) = record(what, Why.NotAllowed)

    @Synchronized
    private fun record(what: What, why: Why) {
        if (isAppOpen()) return
        prefs().edit()
            .putString(STOP_WHAT, what.name)
            .putString(STOP_WHY, why.name)
            .putLong(STOP_AT, System.currentTimeMillis())
            .apply()
        mutableChanges.update { it + 1 }
    }

    /** The last time Android stopped the downloads or the upscaling outside the app, in the last day, or null. */
    fun lastStop(): Stop? {
        val prefs = prefs()
        val at = prefs.getLong(STOP_AT, 0L)
        if (System.currentTimeMillis() - at > 24 * 60 * 60 * 1000L) return null
        val what = What.entries.firstOrNull { it.name == prefs.getString(STOP_WHAT, null) } ?: return null
        val why = Why.entries.firstOrNull { it.name == prefs.getString(STOP_WHY, null) } ?: return null
        return Stop(what, why, at)
    }
}
// KMK <--
