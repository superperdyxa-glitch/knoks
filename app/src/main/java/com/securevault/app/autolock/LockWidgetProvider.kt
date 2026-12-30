package com.securevault.app.autolock

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast
import com.securevault.app.R
import com.securevault.app.crypto.VaultSession

/**
 * Виджет «Заблокировать»: одна кнопка на рабочем столе —
 * мастер-ключ из памяти стёрт, автосон прячет приложения папки
 * (см. LockBus-слушатель в SecureVaultApp).
 */
class LockWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val intent = Intent(context, LockWidgetProvider::class.java).setAction(ACTION_LOCK_NOW)
        val pending = PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_lock)
            views.setOnClickPendingIntent(R.id.widgetRoot, pending)
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_LOCK_NOW) {
            VaultSession.lock()
            LockBus.fire()
            Toast.makeText(context, R.string.widget_locked, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val ACTION_LOCK_NOW = "com.securevault.app.action.WIDGET_LOCK_NOW"
    }
}
