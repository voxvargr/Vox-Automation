package dev.voxvargr.automation;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.util.LinkedHashMap;
import java.util.Map;

/** Static launcher entry. Widget updates never open chat, acquire networking or submit a run. */
public final class AiChatWidgetProvider extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        for (int id : widgetIds) manager.updateAppWidget(id, views(context));
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        manager.updateAppWidget(id, views(context));
    }

    /** True means the launcher accepted the request; placement still belongs to its confirmation UI. */
    public static boolean requestPin(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null || !manager.isRequestPinAppWidgetSupported()) return false;
        try {
            return manager.requestPinAppWidget(new ComponentName(context, AiChatWidgetProvider.class), null, null);
        } catch (IllegalArgumentException | IllegalStateException unavailableLauncher) {
            return false;
        }
    }

    static Intent openIntent(Context context) {
        return new Intent(context, AiChatActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static PendingIntent openPendingIntent(Context context) {
        return PendingIntent.getActivity(context, 0, openIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static RemoteViews views(Context context) {
        Map<SizeF, RemoteViews> sizes = new LinkedHashMap<>();
        sizes.put(new SizeF(56, 56), tile(context, R.layout.widget_ai_chat_compact));
        sizes.put(new SizeF(120, 56), tile(context, R.layout.widget_ai_chat_wide));
        return new RemoteViews(sizes);
    }

    static RemoteViews tile(Context context, int layout) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layout);
        views.setOnClickPendingIntent(R.id.widget_ai_chat_root, openPendingIntent(context));
        views.setContentDescription(R.id.widget_ai_chat_root, context.getString(R.string.ai_chat_widget_open));
        return views;
    }
}
