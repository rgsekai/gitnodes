package moe.rgsekai.gitnodes.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.notifications.NotificationRepository
import moe.rgsekai.gitnodes.ui.MainActivity

class CiStatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_WIDGET) {
            val app = context.applicationContext as? GitNodesApp ?: return
            val repo = NotificationRepository(context.applicationContext, app.configStore)
            Thread {
                repo.fetchAllSync(workflowsOnly = true)
            }.start()
        }
    }

    companion object {
        private const val ACTION_REFRESH_WIDGET = "moe.rgsekai.gitnodes.ACTION_REFRESH_CI_WIDGET"
        private const val PREFS_WIDGET = "gitnodes_widget_state"
        private const val KEY_TITLE = "ci_title"
        private const val KEY_SUBTITLE = "ci_subtitle"

        fun saveSummary(context: Context, title: String, subtitle: String) {
            context.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TITLE, title)
                .putString(KEY_SUBTITLE, subtitle)
                .apply()
            requestUpdate(context)
        }

        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, CiStatusWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                for (id in ids) {
                    updateWidget(context, manager, id)
                }
            }
        }

        private fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val prefs = context.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)
            val title = prefs.getString(KEY_TITLE, null)
                ?: context.getString(R.string.widget_ci_default_title)
            val subtitle = prefs.getString(KEY_SUBTITLE, null)
                ?: context.getString(R.string.widget_ci_default_subtitle)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                appWidgetId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val refreshIntent = Intent(context, CiStatusWidgetProvider::class.java).apply {
                action = ACTION_REFRESH_WIDGET
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                appWidgetId + 1000,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val views = RemoteViews(context.packageName, R.layout.widget_ci_status).apply {
                setTextViewText(R.id.widgetCiTitle, title)
                setTextViewText(R.id.widgetCiSubtitle, subtitle)
                setOnClickPendingIntent(R.id.widgetRoot, openPending)
                setOnClickPendingIntent(R.id.widgetRefreshButton, refreshPending)
            }
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
