package dev.voxvargr.automation;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.view.*;
import android.widget.*;

import androidx.test.core.app.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.*;

@RunWith(AndroidJUnit4.class)
public final class FlashUiTest {
    @Test
    public void bottomNavigationAndAllSectionsRetainExpansionOnRecreation() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        try (ActivityScenario<MainActivity> main =
                ActivityScenario.launch(new Intent(context, MainActivity.class))) {
            main.onActivity(
                    activity -> {
                        Button flash = find(activity.getWindow().getDecorView(), "Flash-a-holic >");
                        if (flash == null)
                            flash = find(activity.getWindow().getDecorView(), "Flash-a-holic v");
                        assertNotNull(flash);
                        View section = (View) flash.getParent();
                        ViewGroup parent = (ViewGroup) section.getParent();
                        assertSame(section, parent.getChildAt(parent.getChildCount() - 1));
                    });
        }
        context.getSharedPreferences("flash-options", 0)
                .edit()
                .putBoolean("expanded:Create Backup", false)
                .commit();
        try (ActivityScenario<FlashActivity> screen =
                ActivityScenario.launch(new Intent(context, FlashActivity.class))) {
            screen.onActivity(
                    activity -> {
                        for (String name :
                                Arrays.asList(
                                        "Create Backup",
                                        "Restore Backup",
                                        "Vox Ecosystem",
                                        "Applications & Data",
                                        "Root Modules",
                                        "Root & System Settings",
                                        "Files & Storage",
                                        "Remote Backups",
                                        "Scheduled Backups",
                                        "Backup History",
                                        "Compatibility & Verification")) {
                            assertNotNull(
                                    name, find(activity.getWindow().getDecorView(), name + " >"));
                        }
                        find(activity.getWindow().getDecorView(), "Create Backup >").performClick();
                        assertTrue(
                                context.getSharedPreferences("flash-options", 0)
                                        .getBoolean("expanded:Create Backup", false));
                    });
            screen.recreate();
            screen.onActivity(
                    activity ->
                            assertNotNull(
                                    find(activity.getWindow().getDecorView(), "Create Backup v")));
        }
    }

    private static Button find(View root, String label) {
        if (root instanceof Button && label.contentEquals(((Button) root).getText()))
            return (Button) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = find(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}
