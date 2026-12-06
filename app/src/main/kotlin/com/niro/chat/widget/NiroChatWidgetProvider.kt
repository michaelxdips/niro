package com.niro.chat.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.niro.chat.NiroApplication
import com.niro.chat.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home-screen widget: the last conversation's title plus one action that starts a new chat.
 *
 * `AppWidgetProvider` and [RemoteViews] are used because `androidx.glance` is not in this build's
 * dependency cache. The widget reads the title from the same Room rows the drawer shows, on a
 * background thread through `goAsync()`, so `onUpdate` does not block the broadcast and the widget
 * cannot show a title that is not stored.
 */
class NiroChatWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        scope.launch {
            try {
                val title = lastConversationTitle(appContext)
                val views = buildViews(appContext, title)
                appWidgetIds.forEach { id -> appWidgetManager.updateAppWidget(id, views) }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun buildViews(context: Context, title: String): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_niro_chat).apply {
            setTextViewText(R.id.widget_title, title)
            setOnClickPendingIntent(R.id.widget_root, NiroWidgetIntents.openAppPendingIntent(context))
            setOnClickPendingIntent(R.id.widget_new_chat, NiroWidgetIntents.newChatPendingIntent(context))
        }

    /**
     * The most recently updated conversation, or a plain prompt when there is none. A database this
     * build cannot open is not a crash path for the launcher process: the widget falls back to the
     * prompt and the app itself explains the problem when opened.
     */
    private suspend fun lastConversationTitle(context: Context): String {
        val container = (context as? NiroApplication)?.container
            ?: return context.getString(R.string.niro_widget_empty)
        if (container.databaseOpenError != null) return context.getString(R.string.niro_widget_empty)
        val title = runCatching {
            container.chat.conversationsOnce()
                .firstOrNull()
                ?.title
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
        return title ?: context.getString(R.string.niro_widget_empty)
    }

    companion object {
        /** Outlives one broadcast: the update may finish after the receiver returns. */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Requests an async widget refresh whenever the conversation list changes. */
        fun requestRefresh(context: Context) {
            val appContext = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(appContext, NiroChatWidgetProvider::class.java))
            }.getOrNull() ?: intArrayOf()
            if (ids.isEmpty()) return
            val intent = Intent(appContext, NiroChatWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            appContext.sendBroadcast(intent)
        }
    }
}
