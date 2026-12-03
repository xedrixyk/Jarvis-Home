package com.jarvis.home

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The home-screen widget: four quick-tap buttons (Netflix, YouTube, power
 * on, power off) that talk to the TV directly, without opening the app at
 * all. Controls whichever TV is currently saved in the app's settings - the
 * same one the main screen shows and controls.
 */
class JarvisWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val command = when (intent.action) {
            ACTION_NETFLIX -> TvCommand.OpenApp("netflix", "Netflix")
            ACTION_YOUTUBE -> TvCommand.OpenApp("youtube", "YouTube")
            ACTION_POWER_ON -> TvCommand.TurnOn
            ACTION_POWER_OFF -> TvCommand.TurnOff
            else -> return
        }
        // Talking to the TV means a network call, which can't happen on the
        // thread that delivered this tap - goAsync() buys a few extra
        // seconds to finish that work before Android is allowed to
        // consider this broadcast done.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runWidgetCommand(context, command)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun runWidgetCommand(context: Context, command: TvCommand) {
        val prefs = context.getSharedPreferences("jarvis_home", Context.MODE_PRIVATE)
        val ip = prefs.getString(PREF_IP, null)
        if (ip.isNullOrEmpty()) {
            showFeedback(context, "Set up the TV in the app first", success = false)
            return
        }
        val mac = prefs.getString(PREF_MAC, null)
        val tv = TvRemote(ip, mac, context.applicationContext)
        showFeedback(context, "Working on it…", success = null)
        val result = when (command) {
            is TvCommand.OpenApp -> tv.openApp(command.appKey)
            is TvCommand.TurnOn -> {
                tv.wakeOnLan()
                tv.wakeScreen()
            }
            is TvCommand.TurnOff -> tv.sleepScreen()
            else -> return
        }
        result.fold(
            onSuccess = { showFeedback(context, "Done", success = true) },
            onFailure = { showFeedback(context, "Couldn't reach the TV", success = false) },
        )
    }

    /** Briefly shows what happened in the widget's small status line, since
     * there's no app screen open right now to show it on instead. [success]
     * colors the text to match: green for good news, red for trouble, the
     * plain accent color while something's still in flight (null). */
    private fun showFeedback(context: Context, message: String, success: Boolean?) {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val widgetIds = appWidgetManager.getAppWidgetIds(ComponentName(context, JarvisWidgetProvider::class.java))
        val colorRes = when (success) {
            true -> R.color.status_success
            false -> R.color.status_error
            null -> R.color.status_working
        }
        val color = ContextCompat.getColor(context, colorRes)
        for (id in widgetIds) {
            val views = buildViews(context)
            views.setTextViewText(R.id.widgetStatus, message)
            views.setTextColor(R.id.widgetStatus, color)
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    private fun buildViews(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_jarvis)
        views.setOnClickPendingIntent(R.id.widgetNetflixButton, actionPendingIntent(context, ACTION_NETFLIX))
        views.setOnClickPendingIntent(R.id.widgetYoutubeButton, actionPendingIntent(context, ACTION_YOUTUBE))
        views.setOnClickPendingIntent(R.id.widgetPowerOnButton, actionPendingIntent(context, ACTION_POWER_ON))
        views.setOnClickPendingIntent(R.id.widgetPowerOffButton, actionPendingIntent(context, ACTION_POWER_OFF))
        return views
    }

    private fun actionPendingIntent(context: Context, action: String): PendingIntent {
        val intent = Intent(context, JarvisWidgetProvider::class.java).apply { this.action = action }
        return PendingIntent.getBroadcast(
            context,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        // Same SharedPreferences keys MainActivity saves the TV's IP/MAC
        // under, so the widget always controls whatever TV is set up there.
        private const val PREF_IP = "tv_ip"
        private const val PREF_MAC = "tv_mac"

        private const val ACTION_NETFLIX = "com.jarvis.home.widget.NETFLIX"
        private const val ACTION_YOUTUBE = "com.jarvis.home.widget.YOUTUBE"
        private const val ACTION_POWER_ON = "com.jarvis.home.widget.POWER_ON"
        private const val ACTION_POWER_OFF = "com.jarvis.home.widget.POWER_OFF"
    }
}
