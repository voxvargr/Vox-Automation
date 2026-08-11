package dev.voxvargr.automation;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DashcamModeWidgetProvider extends AppWidgetProvider {
    private static final String ACTION_TOGGLE =
            "dev.voxvargr.automation.action.TOGGLE_DASHCAM_MODE";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateWidget(context, manager, appWidgetId);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null || !ACTION_TOGGLE.equals(intent.getAction())) {
            return;
        }
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                DashcamModeController.toggle(appContext, "home widget");
            } finally {
                updateAll(appContext);
                pendingResult.finish();
            }
        });
    }

    static void updateAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName provider = new ComponentName(context, DashcamModeWidgetProvider.class);
        int[] ids = manager.getAppWidgetIds(provider);
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        boolean enabled = AutomationPrefs.get(context)
                .getBoolean(AutomationPrefs.DASHCAM_MODE, false);
        boolean switching = AutomationPrefs.get(context)
                .getBoolean(AutomationPrefs.DASHCAM_MODE_SWITCHING, false);
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_dashcam_mode);
        views.setTextViewText(R.id.widget_dashcam_status,
                switching ? "Switching" : enabled ? "AA blocked" : "AA ready");
        views.setInt(
                R.id.widget_dashcam_root,
                "setBackgroundResource",
                switching
                        ? R.drawable.widget_dashcam_switching
                        : enabled ? R.drawable.widget_dashcam_on : R.drawable.widget_dashcam_off
        );
        Intent toggleIntent = new Intent(context, DashcamModeWidgetProvider.class)
                .setAction(ACTION_TOGGLE);
        PendingIntent toggle = PendingIntent.getBroadcast(
                context,
                0,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_dashcam_root, toggle);
        manager.updateAppWidget(appWidgetId, views);
    }
}
