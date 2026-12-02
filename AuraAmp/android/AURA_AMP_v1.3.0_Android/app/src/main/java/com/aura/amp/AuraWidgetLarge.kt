package com.aura.amp

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** 4x3 / 4x4 Focus / Cover Card home-screen widget. */
class AuraWidgetLarge : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            AuraWidgetEngine.draw(context, appWidgetManager, id, AuraWidgetEngine.WidgetSize.LARGE)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        AuraWidgetEngine.draw(context, appWidgetManager, appWidgetId, AuraWidgetEngine.WidgetSize.LARGE)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        AuraWidgetEngine.refreshAll(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (AuraWidgetEngine.ACTION_COMMAND == intent.action) {
            AuraWidgetEngine.handleCommand(
                context,
                intent.getStringExtra(AuraWidgetEngine.EXTRA_COMMAND),
                goAsync()
            )
        }
    }
}
