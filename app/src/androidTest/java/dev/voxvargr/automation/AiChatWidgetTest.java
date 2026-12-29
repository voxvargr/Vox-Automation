package dev.voxvargr.automation;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ActivityInfo;
import android.os.Process;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.RemoteViews;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** Inspects widget registration/rendering and its immutable launch token without launching chat. */
@RunWith(AndroidJUnit4.class)
public final class AiChatWidgetTest {
    @Test public void launcherDiscoversStaticPrivateTwoByOneResizableWidget() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ComponentName component = new ComponentName(context, AiChatWidgetProvider.class);
        ActivityInfo receiver = context.getPackageManager().getReceiverInfo(component, PackageManager.GET_META_DATA);
        assertFalse(receiver.exported);
        assertTrue(receiver.enabled);
        assertEquals(R.xml.ai_chat_widget_info, receiver.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER));
        AppWidgetProviderInfo found = null;
        for (AppWidgetProviderInfo provider : AppWidgetManager.getInstance(context).getInstalledProvidersForProfile(Process.myUserHandle()))
            if (component.equals(provider.provider)) found = provider;
        assertNotNull("Launcher must discover the registered widget", found);
        assertEquals("Vox AI Chat", found.loadLabel(context.getPackageManager()));
        assertEquals(0, found.updatePeriodMillis);
        assertEquals(2, found.targetCellWidth);
        assertEquals(1, found.targetCellHeight);
        assertTrue((found.resizeMode & AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0);
        assertTrue(found.minResizeWidth < found.minWidth);
        assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, found.widgetCategory);
    }

    @Test public void widgetLaunchTokenOnlyOpensExistingChatAndCannotAcceptFillInContent() {
        Context context = ApplicationProvider.getApplicationContext();
        Intent intent = AiChatWidgetProvider.openIntent(context);
        assertEquals(new ComponentName(context, AiChatActivity.class), intent.getComponent());
        assertEquals(Intent.ACTION_MAIN, intent.getAction());
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER));
        assertNull(intent.getData());
        assertNull(intent.getExtras());
        assertNull(intent.getClipData());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP,
                intent.getFlags());
        PendingIntent pending = AiChatWidgetProvider.openPendingIntent(context);
        assertTrue(pending.isImmutable());
        assertTrue(pending.isActivity());
        assertEquals(context.getPackageName(), pending.getCreatorPackage());
        assertEquals(pending, PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE));
    }

    @Test public void compactAndWideRemoteViewsHaveOneAccessibleLargeOpenTarget() {
        Context context = ApplicationProvider.getApplicationContext();
        for (int layout : new int[]{R.layout.widget_ai_chat_compact, R.layout.widget_ai_chat_wide}) {
            RemoteViews views = AiChatWidgetProvider.tile(context, layout);
            assertEquals(layout, views.getLayoutId());
            View applied = views.apply(context, new FrameLayout(context));
            View target = applied.findViewById(R.id.widget_ai_chat_root);
            assertNotNull(target);
            assertEquals(context.getString(R.string.ai_chat_widget_open), target.getContentDescription());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, target.getImportantForAccessibility());
            assertTrue(target.isClickable());
            float density = context.getResources().getDisplayMetrics().density;
            assertTrue(target.getMinimumWidth() >= Math.round(48 * density));
            assertTrue(target.getMinimumHeight() >= Math.round(48 * density));
        }
        assertNotNull(AiChatWidgetProvider.views(context));
    }
}
