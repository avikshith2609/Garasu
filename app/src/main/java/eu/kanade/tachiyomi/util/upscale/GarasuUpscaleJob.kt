package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR

// KMK -->
/**
 * Garasu: runs [GarasuChapterUpscaler] in the foreground (a notification with its progress): for chapters that
 * were downloaded before upscaling, only while the device charges (WorkManager stops it when the charger goes);
 * for the few pages a download left (a page failed, or it stopped and went on), straight away. New downloads are
 * upscaled as they download, and the reader upscales pages just ahead of the one being read.
 */
class GarasuUpscaleJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(
            Notifications.ID_GARASU_UPSCALE,
            notification(GarasuChapterUpscaler.status.value),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )

    override suspend fun doWork(): Result {
        if (!GarasuChapterUpscaler.isEnabled() || GarasuChapterUpscaler.isUnsupported()) return Result.success()
        // The other job (the one that waits for a charger, or the one that doesn't) is at it: it does the work
        if (GarasuChapterUpscaler.isBusy) return Result.success()
        setForegroundSafely()
        coroutineScope {
            val updates = launch {
                GarasuChapterUpscaler.status.collectLatest { status ->
                    if (status.running) applicationContext.notify(Notifications.ID_GARASU_UPSCALE, notification(status))
                    // At most once a second
                    delay(1_000)
                }
            }
            try {
                withContext(Dispatchers.IO) { GarasuChapterUpscaler.run() }
            } finally {
                updates.cancel()
                NotificationManagerCompat.from(applicationContext).cancel(Notifications.ID_GARASU_UPSCALE)
            }
        }
        return Result.success()
    }

    private fun notification(status: GarasuChapterUpscaler.Status) =
        applicationContext.notificationBuilder(Notifications.CHANNEL_GARASU_UPSCALE) {
            setSmallIcon(R.drawable.ic_komikku)
            setColor(ContextCompat.getColor(applicationContext, R.color.ic_launcher))
            setContentTitle(applicationContext.stringResource(KMR.strings.garasu_upscale_notification_title))
            val paused = when (status.paused) {
                GarasuChapterUpscaler.Pause.Battery -> KMR.strings.garasu_upscale_paused_battery
                GarasuChapterUpscaler.Pause.Heat -> KMR.strings.garasu_upscale_paused_heat
                else -> null
            }
            when {
                paused != null -> setContentText(applicationContext.stringResource(paused))
                status.waitingForReader -> setContentText(
                    applicationContext.stringResource(KMR.strings.garasu_upscale_notification_waiting),
                )
                status.chapter != null -> setContentText("${status.manga} · ${status.chapter}")
                else -> setContentText(
                    applicationContext.stringResource(KMR.strings.garasu_upscale_notification_looking),
                )
            }
            if (status.pages > 0) setProgress(status.pages, status.page, false)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setSilent(true)
        }.build()

    companion object {
        private const val TAG = "GarasuUpscale"

        /** The run that doesn't wait for a charger (its own name, so a run waiting for one doesn't hold it up). */
        private const val TAG_NOW = "GarasuUpscaleNow"

        /**
         * Runs the upscaler right after the run in progress: once the device charges, or ([anyPower]) straight away
         * (it then does only what a download left).
         */
        fun start(context: Context, anyPower: Boolean = false) {
            val name = if (anyPower) TAG_NOW else TAG
            val request = OneTimeWorkRequestBuilder<GarasuUpscaleJob>()
                .addTag(TAG)
                .apply {
                    if (!anyPower) setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                }
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
// KMK <--
