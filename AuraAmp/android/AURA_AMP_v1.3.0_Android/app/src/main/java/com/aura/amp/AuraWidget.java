package com.aura.amp;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * 4x2 Horizontal Card home-screen widget (preserved class name so existing pinned widgets
 * upgrade seamlessly in place). Also serves as the central broadcast target for widget actions.
 */
public final class AuraWidget extends AppWidgetProvider {
    public static void refresh(Context c) {
        AuraWidgetEngine.refreshAll(c);
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager wm, int[] ids) {
        for (int id : ids) {
            AuraWidgetEngine.draw(c, wm, id, AuraWidgetEngine.WidgetSize.MEDIUM);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager wm, int id, Bundle newOptions) {
        AuraWidgetEngine.draw(c, wm, id, AuraWidgetEngine.WidgetSize.MEDIUM);
    }

    @Override
    public void onEnabled(Context c) {
        super.onEnabled(c);
        AuraWidgetEngine.refreshAll(c);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        super.onReceive(c, intent);
        if (AuraWidgetEngine.ACTION_COMMAND.equals(intent.getAction())) {
            AuraWidgetEngine.handleCommand(
                    c,
                    intent.getStringExtra(AuraWidgetEngine.EXTRA_COMMAND),
                    goAsync()
            );
        }
    }
}
