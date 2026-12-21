package eu.kanade.tachiyomi.util.upscale

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
 * Garasu: runs [GarasuChapterUpscaler] in the foreground (a notification with its progress), whenever there's
 * something to do (no charger or battery level needed): chapters downloaded before upscaling, and the pages a
 * download left. New downloads are upscaled as they download, and the reader upscales pages just ahead of the one
 * being read.
 */
class GarasuUpscaleJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(
            Notifications.ID_GARASU_UPSCALE,
            notification(GarasuChapterUpscaler.status.value),
            // Media processing where there's such a kind (Android 15 and up): it has its own daily limit outside
            // the app, so a long run of upscaling doesn't use up the downloads' (data sync)
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                else -> 0
            },
        )

    override suspend fun doWork(): Result {
        if (!GarasuChapterUpscaler.isEnabled() || GarasuChapterUpscaler.isUnsupported()) return Result.success()
        if (!setForegroundSafely()) GarasuBackgroundStats.recordNotAllowed(GarasuBackgroundStats.What.Upscaling)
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
                if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    GarasuBackgroundStats.recordStop(GarasuBackgroundStats.What.Upscaling, stopReason)
                }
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

        /** The work's name (a new one: work queued under the older names waited for a charger). */
        private const val NAME = "GarasuUpscaleRun"

        /** Names older builds queued the work under. */
        private val OLD_NAMES = listOf("GarasuUpscale", "GarasuUpscaleNow")

        /** Runs the upscaler now, or right after the run in progress. */
        fun start(context: Context) {
            val workManager = WorkManager.getInstance(context)
            OLD_NAMES.forEach { workManager.cancelUniqueWork(it) }
            val request = OneTimeWorkRequestBuilder<GarasuUpscaleJob>()
                .addTag(TAG)
                .build()
            workManager.enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
// KMK <--
