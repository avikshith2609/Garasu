package tachiyomi.presentation.widget.garasu

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

abstract class GarasuWidgetReceiver(private val kind: WidgetKind) : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) =
        update(context, widgetIds)

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        widgetId: Int,
        newOptions: Bundle,
    ) = update(context, intArrayOf(widgetId))

    override fun onDeleted(context: Context, widgetIds: IntArray) = WidgetLook.forget(context, widgetIds)

    private fun update(context: Context, widgetIds: IntArray) {
        val pending = goAsync()
        scope.launch {
            try {
                // (Android stops a receiver that takes over 10 seconds)
                withTimeoutOrNull(9.seconds) {
                    GarasuWidgets.update(context.applicationContext, kind, widgetIds)
                }
            } finally {
                pending?.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

class ContinueReadingWidgetReceiver : GarasuWidgetReceiver(WidgetKind.ContinueReading)
