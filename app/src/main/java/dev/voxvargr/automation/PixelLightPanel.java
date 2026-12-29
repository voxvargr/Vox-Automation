package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.os.Build;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Optional local lighting controls. Rendering never requests root or Shizuku permission. */
final class PixelLightPanel {
    private static final String[] PATTERNS = PixelLightEffects.ids();
    private static final String[] COLOR_MODES = {"icon", "custom", "wallpaper", "rainbow"};
    private static final String[] CATEGORY_IDS = {"notifications", "calls", "charging", "low_battery",
            "dnd", "camera", "microphone", "gemini"};
    private static final String[] CATEGORY_LABELS = {"Notifications", "Incoming calls", "Charging",
            "Low battery", "Do Not Disturb", "Camera indicator", "Microphone indicator", "Gemini"};
    private static final String[] WEEKDAYS = {"Monday", "Tuesday", "Wednesday", "Thursday", "Friday",
            "Saturday", "Sunday"};
    private static final int REQUEST_CONTACTS = 7060;

    private final Activity activity;
    private final LinearLayout root;
    private final Switch enabled;
    private final TextView status;
    private final TextView summary;
    private final TextView capabilities;
    private final TextView readiness;
    private final TextView controller;
    private final Button pause;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean rendering;
    private boolean closed;

    PixelLightPanel(Activity activity) {
        this.activity = activity;
        root = column();
        root.setPadding(0, dp(10), 0, dp(4));
        enabled = toggle("Enable Pixel light controls");
        root.addView(enabled);
        root.addView(text("Control the rear Pixel light with native hardware effects. Enabling reviews "
                + "Google's current light settings first. Other lighting apps must release the light.", 13));
        root.addView(text("Choose notification apps or add matching rules for alerts. Turn on Ambient "
                + "lighting separately for a background effect between alerts; it starts Off. By default, "
                + "notification lights wait for the screen to turn off. Local alerts need notification access.", 13));
        status = text("", 14);
        status.setTextIsSelectable(true);
        root.addView(status);
        summary = text("", 13);
        root.addView(summary);
        readiness = text("", 13);
        root.addView(readiness);
        controller = text("", 12);
        root.addView(controller);
        capabilities = text("", 12);
        root.addView(capabilities);
        root.addView(button("Access method and permissions", this::access));
        root.addView(button("Check support", () -> PixelLightRuntime.inspect(activity)));
        root.addView(button("Accept tested hardware", () -> PixelLightRuntime.confirmHardware(activity)));
        root.addView(button("Appearance and pattern preview", this::appearance));
        root.addView(button("Ambient lighting", this::ambient));
        root.addView(button("Test physical LED order", () -> PixelLightRuntime.test(activity, "test_order")));
        root.addView(button("Test helper exit", () -> PixelLightRuntime.testHelperExit(activity)));
        root.addView(text("Physical checks: observe the five-second test end dark, test helper exit, and "
                + "check LED order folded and unfolded before accepting this hardware.", 12));
        root.addView(button("Choose notification apps", this::chooseApps));
        root.addView(button("Notification access", this::notificationAccess));
        root.addView(text("Notification access reads local alerts. Paired forwarded alerts use Vox's "
                + "existing delivery path and do not require this local listener.", 12));
        root.addView(button("Per-app colours and effects", this::editApp));
        root.addView(button("Notification behaviour", this::notificationSettings));
        root.addView(button("Text and conversation rules", this::rules));
        root.addView(button("Calls, charging and Do Not Disturb", this::indicators));
        root.addView(button("Quiet hours and weekdays", () -> quiet(null)));
        root.addView(button("Screen, posture and power conditions", this::conditions));
        root.addView(button("Camera, microphone and Gemini", this::privacy));
        root.addView(button("Indicator priority", this::priority));
        pause = button("Pause lights", this::pauseMenu);
        root.addView(pause);
        root.addView(button("Pause individual categories", this::categoryPause));
        root.addView(button("Stop preview", () -> { PixelLightRuntime.stopTest(activity); refresh(); }));
        root.addView(button("Disable and restore Google settings", this::restore));
        root.addView(button("Diagnostics and share", this::diagnostics));
        root.addView(button("Open-source licenses", this::licenses));
        root.addView(text("Vox settings export/import includes lighting choices. Import leaves this "
                + "hardware feature Off. Root approvals, observed identities and hardware acceptance stay on this phone.", 12));
        enabled.setOnCheckedChangeListener((view, checked) -> {
            if (rendering || closed) return;
            if (checked) PixelLightRuntime.prepareEnable(activity);
            else PixelLightRuntime.setEnabled(activity, false);
            refresh();
        });
        refresh();
    }

    View view() { return root; }

    void refresh() {
        if (closed) return;
        JSONObject config = PixelLightStore.load(activity);
        rendering = true;
        enabled.setChecked(config.optBoolean("enabled"));
        rendering = false;
        String runtime = PixelLightStore.status(activity);
        status.setText(runtime == null || runtime.isEmpty() ? "Off. Check support to inspect this phone." : runtime);
        long until = config.optLong("pauseUntil");
        String pauseText = until <= System.currentTimeMillis() ? ""
                : until == Long.MAX_VALUE ? " · Paused until resumed"
                : " · Paused until " + DateFormat.getTimeInstance(DateFormat.SHORT).format(until);
        JSONObject ambient = config.optJSONObject("ambient");
        String ambientSummary = ambient != null && ambient.optBoolean("enabled")
                ? "Ambient on · Brightness " + ambient.optInt("brightness", 90) + "%" : "Ambient off";
        summary.setText(("shizuku".equals(config.optString("access")) ? "Shizuku" : "Root")
                + " · Brightness " + config.optInt("brightness", 90) + "% · "
                + enabledApps(config) + " enabled apps" + pauseText + "\n" + ambientSummary);
        readiness.setText("Screen " + (interactive() ? "on" : "off") + " · Alert screen-off-only "
                + (config.optBoolean("screenOffOnly", true) ? "on" : "off")
                + "\nLocal notification access: " + (notificationAccessGranted() ? "granted" : "not granted"));
        JSONObject runtimeSnapshot = PixelLightRuntime.diagnostics(activity);
        controller.setText(controllerSummary(runtimeSnapshot));
        JSONObject probe = PixelLightStore.probe(activity);
        JSONObject detectors = probe.optJSONObject("detectors");
        String checked = probe.optLong("checkedAt") > 0 ? " · " + time(probe.optLong("checkedAt")) : "";
        capabilities.setText("Last capability check (cached): "
                + (probe.length() == 0 ? "not checked" : safeStatus(probe.optString("status", "unknown")))
                + checked + (detectors == null ? "" : "\n" + detectorSummary(detectors)));
        pause.setText(until > System.currentTimeMillis() ? "Resume or change pause" : "Pause lights");
    }

    void close() { closed = true; worker.shutdownNow(); }

    private void access() {
        JSONObject config = PixelLightStore.load(activity);
        LinearLayout content = column();
        content.addView(text("Choose access explicitly. Changing it releases the previous session. "
                + "Shizuku must be installed, running and approved. Vox does not pair wireless ADB.", 13));
        Spinner method = new Spinner(activity);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item,
                new String[]{"Root", "Shizuku"});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        method.setAdapter(adapter);
        method.setSelection("shizuku".equals(config.optString("access")) ? 1 : 0);
        method.setContentDescription("Lighting access method"); content.addView(method);
        new AlertDialog.Builder(activity).setTitle("Lighting access")
                .setView(scroll(content))
                .setPositiveButton("Use and grant selected access", (dialog, which) -> {
                    String selected = method.getSelectedItemPosition() == 1 ? "shizuku" : "root";
                    saveValue("access", selected);
                    PixelLightRuntime.requestAccess(activity, selected);
                })
                .setNeutralButton("Notification access", (dialog, which) -> {
                    notificationAccess();
                }).setNegativeButton("Close", null).show();
    }

    private void notificationAccess() {
        try { activity.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
        catch (RuntimeException unavailable) { message("Android notification access settings are unavailable."); }
    }

    private void appearance() {
        JSONObject config = PixelLightStore.load(activity);
        Form form = new Form("Appearance and pattern preview", config);
        form.range("brightness", "Light brightness", 0, 100, 90, "%");
        form.note("Alerts dim by 10 percentage points every 10 seconds, stopping at 25%. "
                + "A lower selected brightness stays lower.");
        form.effectSpeed("speed", "Effect speed");
        form.pattern("defaultPattern", "Default pattern", "pulse");
        form.choice("defaultColorMode", "Default colour", COLOR_MODES,
                new String[]{"App icon palette", "Custom colour", "Wallpaper palette", "Rainbow"}, "icon", false);
        form.color("defaultColor", "Custom default colour", 0x80bfff);
        form.preview();
        form.note("Patterns use the firmware's bounded effects. Some names share an efficient hardware "
                + "equivalent. Brightness and timing are limited by the detected firmware.");
        form.extra("Save and test the physical light for 5 seconds", () -> {
            if (form.commit()) {
                PixelLightRuntime.test(activity, PixelLightStore.load(activity).optString("defaultPattern", "pulse"));
                if (form.dialog != null) form.dialog.dismiss();
            }
        });
        form.show();
    }

    private void ambient() {
        Form form = new Form("Ambient lighting", PixelLightStore.load(activity));
        form.note("An optional background effect runs between alerts. Calls and other indicators take "
                + "priority, then the ambient effect returns. The Pixel master switch must also be on.");
        form.flag("ambient.enabled", "Enable ambient lighting", false);
        form.pattern("ambient.pattern", "Ambient pattern", "solid");
        form.choice("ambient.colorMode", "Ambient colour", new String[]{"custom", "rainbow"},
                new String[]{"Custom colour", "Rainbow"}, "custom", false);
        form.color("ambient.color", "Ambient custom colour", 0x80bfff);
        form.range("ambient.brightness", "Ambient brightness (maximum 90%)", 0, 90, 90, "%");
        form.effectSpeed("ambient.speed", "Ambient effect speed");
        form.flag("ambient.screenOffOnly", "Only show ambient while the screen is off", false);
        form.flag("ambient.respectQuiet", "Pause ambient during quiet hours", true);
        form.flag("ambient.respectDnd", "Pause ambient during Do Not Disturb", false);
        form.note("Brightness starts at 90%. While idle, ambient falls by 10 percentage points per hour "
                + "to a minimum of 25%, and resets to your selected brightness when you unlock the phone. "
                + "Ambient loops on the light hardware without the "
                + "60-second alert stop or alert-budget rest. Normal alerts keep their existing limits. "
                + "Global pause, Battery Saver and camera/pocket conditions still apply. Ambient's "
                + "screen setting is independent of the notification screen-off setting.");
        form.show();
    }

    private void notificationSettings() {
        Form form = new Form("Notification behaviour", PixelLightStore.load(activity));
        form.choice("notificationMode", "Several pending notifications",
                new String[]{"newest", "cycle", "split", "one_led"},
                new String[]{"Newest first", "Cycle through apps", "Split the light", "One LED per app"}, "newest", false);
        form.choice("splitPattern", "Split / one-LED ambient pattern",
                new String[]{"breathe", "solid", "spotlight", "rotate"},
                new String[]{"Breathe", "Steady", "Spotlight", "Rotate"}, "breathe", false);
        form.range("splitBrightness", "Split / one-LED brightness", 0, 100, 90, "%");
        form.effectSpeed("splitSpeed", "Split / one-LED speed");
        form.flag("announce", "Announce app patterns in split and one-LED modes", false);
        form.number("heartbeatSeconds", "Seconds between pending-alert heartbeats", 2, 60, 6);
        form.number("alertSeconds", "New-alert duration in seconds", 1, 60, 10);
        form.number("autoDismissSeconds", "Stop pending light after seconds (0 = until notification removed)", 0, 7200, 7200);
        form.note("Removing a notification removes its pending light. Quiet forwarded recovery updates "
                + "do not create a fresh announcement. The system's notification and DND settings still apply.");
        form.show();
    }

    private void chooseApps() {
        loadApps(items -> {
            JSONObject apps = object(PixelLightStore.load(activity), "apps");
            boolean[] selected = new boolean[items.size()];
            String[] labels = new String[items.size()];
            for (int i = 0; i < items.size(); i++) {
                AppChoice app = items.get(i);
                labels[i] = app.label + "\n" + app.pkg;
                JSONObject rule = apps.optJSONObject(app.pkg);
                selected[i] = rule != null && rule.optBoolean("enabled", true);
            }
            new AlertDialog.Builder(activity).setTitle("Apps that may light the Pixel")
                    .setMultiChoiceItems(labels, selected, (dialog, which, checked) -> selected[which] = checked)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Save", (dialog, which) -> {
                        JSONObject newest = PixelLightStore.load(activity);
                        JSONObject updated = object(newest, "apps");
                        for (int i = 0; i < items.size(); i++) {
                            String pkg = items.get(i).pkg;
                            JSONObject app = updated.optJSONObject(pkg);
                            if (app == null && !selected[i]) continue;
                            if (app == null) app = new JSONObject();
                            put(app, "enabled", selected[i]);
                            put(updated, pkg, app);
                        }
                        put(newest, "apps", updated);
                        save(newest);
                    }).show();
        });
    }

    private void editApp() {
        loadApps(items -> {
            if (items.isEmpty()) { message("No launcher or observed notification apps are available."); return; }
            String[] labels = new String[items.size()];
            for (int i = 0; i < items.size(); i++) labels[i] = items.get(i).label + "\n" + items.get(i).pkg;
            new AlertDialog.Builder(activity).setTitle("Edit an app")
                    .setItems(labels, (dialog, which) -> appRule(items.get(which))).setNegativeButton("Close", null).show();
        });
    }

    private void appRule(AppChoice app) {
        JSONObject config = PixelLightStore.load(activity);
        JSONObject value = copy(object(config, "apps").optJSONObject(app.pkg));
        Form form = new Form(app.label + " light", value);
        form.flag("enabled", "Enable this app", true);
        form.choice("colorMode", "Colour source", COLOR_MODES,
                new String[]{"App icon palette", "Custom colour", "Wallpaper palette", "Rainbow"},
                config.optString("defaultColorMode", "icon"), false);
        form.color("color", "Custom colour", config.optInt("defaultColor", 0x80bfff));
        form.pattern("pattern", "Pattern", config.optString("defaultPattern", "pulse"));
        form.range("brightness", "App brightness", 0, 100, config.optInt("brightness", 90), "%");
        form.effectSpeed("speed", "App effect speed");
        form.flag("announce", "Announce this app's pattern in split and one-LED modes", config.optBoolean("announce"));
        form.flag("respectQuiet", "Respect global quiet hours", true);
        form.flag("respectDnd", "Respect Do Not Disturb for this app", config.optBoolean("respectDnd", true));
        form.flag("faceDownOnly", "Only light this app while face down", false);
        form.schedule("quiet", "Additional quiet hours");
        form.committer = changed -> {
            JSONObject newest = PixelLightStore.load(activity);
            JSONObject apps = object(newest, "apps");
            put(apps, app.pkg, changed);
            put(newest, "apps", apps);
            return save(newest);
        };
        form.extra("Remove app override", () -> {
            JSONObject newest = PixelLightStore.load(activity);
            object(newest, "apps").remove(app.pkg);
            if (save(newest) && form.dialog != null) form.dialog.dismiss();
        });
        form.show();
    }

    private void indicators() {
        Form form = new Form("Calls, charging and Do Not Disturb", PixelLightStore.load(activity));
        form.flag("calls.enabled", "Incoming call light", true);
        form.pattern("calls.pattern", "Incoming call pattern", "pulse");
        form.color("calls.color", "Incoming call colour", 0x66ccff);
        form.pattern("calls.savedPattern", "Saved-contact default pattern", "pulse");
        form.color("calls.savedColor", "Saved-contact default colour", 0x66ccff);
        form.pattern("calls.unknownPattern", "Unidentified-caller default pattern", "pulse");
        form.color("calls.unknownColor", "Unidentified-caller default colour", 0x66ccff);
        form.choice("battery.mode", "Battery light", new String[]{"off", "plug", "charging"},
                new String[]{"Off", "Briefly when power connects", "While charging"}, "off", false);
        form.pattern("battery.pattern", "Battery pattern", "fill");
        form.choice("battery.display", "Battery colour display", new String[]{"gauge", "gradient"},
                new String[]{"Single colour gauge", "Red-to-green gradient gauge"}, "gauge", false);
        form.number("battery.fullTimeoutSeconds", "Seconds to show full charge (0 = while connected)", 0, 1800, 60);
        form.flag("battery.lowEnabled", "Low-battery indicator", false);
        form.number("battery.lowThreshold", "Low-battery threshold (%)", 1, 50, 20);
        form.flag("batteryDim", "Dim notification and call lights below 30% battery", true);
        form.flag("dndIndicator.enabled", "Do Not Disturb indicator", false);
        form.pattern("dndIndicator.pattern", "Do Not Disturb pattern", "dnd_minus");
        form.color("dndIndicator.color", "Do Not Disturb colour", 0x9966cc);
        form.number("dndIndicator.durationSeconds", "Do Not Disturb duration (0 = while active)", 0, 300, 0);
        form.flag("dndIndicator.sweeps", "Sweep the ring when Do Not Disturb starts and ends", false);
        form.note("Call detection uses call notifications. Caller-specific choices belong in Text and "
                + "conversation rules. A saved contact requires a unique contact identifier; redacted or "
                + "unrecognized callers use the unidentified default. Contacts access is optional; no call-log or SMS permission is used.");
        form.show();
    }

    private void conditions() {
        Form form = new Form("Screen, posture and power conditions", PixelLightStore.load(activity));
        form.flag("screenOffOnly", "Only show alert and indicator lights while the screen is off", true);
        form.flag("faceDownOnly", "Only light while face down", false);
        form.flag("pocket", "Suppress while covered or in a pocket", false);
        form.flag("pauseBatterySaver", "Pause during Battery Saver", true);
        form.number("minBattery", "Pause notification lights below battery level (%)", 0, 95, 15);
        form.flag("respectDnd", "Respect Do Not Disturb for alerts", true);
        form.note("Posture and pocket rules require usable sensors. Unsupported or unavailable detectors "
                + "are reported in status. A fold transition rechecks the current screen state.");
        form.show();
    }

    private void privacy() {
        Form form = new Form("Camera, microphone and Gemini", PixelLightStore.load(activity));
        form.choice("cameraMode", "Camera behaviour", new String[]{"ignore", "suppress_rear", "suppress_all", "indicator"},
                new String[]{"Ignore camera", "Keep dark for rear camera", "Keep dark for any camera", "Camera-use indicator"},
                "suppress_rear", false);
        form.pattern("cameraPattern", "Camera indicator pattern", "solid");
        form.color("cameraColor", "Camera indicator colour", 0x00cc66);
        form.flag("microphone", "Microphone-use indicator", false);
        form.pattern("microphonePattern", "Microphone indicator pattern", "pulse");
        form.color("microphoneColor", "Microphone indicator colour", 0xffaa00);
        form.flag("gemini", "Gemini activity indicator", false);
        String[] geminiPatterns = new String[PATTERNS.length + 1];
        String[] geminiLabels = new String[geminiPatterns.length];
        geminiPatterns[0] = ""; geminiLabels[0] = "Automatic listening / thinking / replying";
        for (int i = 0; i < PATTERNS.length; i++) { geminiPatterns[i + 1] = PATTERNS[i]; geminiLabels[i + 1] = PixelLightEffects.label(PATTERNS[i]); }
        form.choice("geminiPattern", "Gemini indicator pattern", geminiPatterns, geminiLabels, "", false);
        form.color("geminiColor", "Gemini indicator colour", 0x80bfff);
        form.note("These optional detectors depend on the detected Android build and selected access "
                + "method. Check support reports unavailable detectors. Vox observes activity; it does not "
                + "record camera or microphone content. Gemini activity is inferred only from supported "
                + "system events and may not distinguish every assistant phase.");
        form.show();
    }

    private void quiet(String ruleId) {
        Form form = new Form("Global quiet hours", PixelLightStore.load(activity));
        form.schedule("quiet", "Quiet hours");
        form.note("Times use this phone's local clock. Overnight schedules belong to their start day. "
                + "Rules can add their own quiet schedule and choose whether to respect this global schedule.");
        form.show();
    }

    private void pauseMenu() {
        String[] labels = {"Resume now", "Pause for 15 minutes", "Pause for 1 hour", "Pause for 2 hours", "Pause for 8 hours", "Pause until morning (7 AM)", "Pause until resumed"};
        long[] durations = {0, 15 * 60_000L, 60 * 60_000L, 2 * 60 * 60_000L, 8 * 60 * 60_000L, -1, Long.MAX_VALUE};
        new AlertDialog.Builder(activity).setTitle("Pause Pixel lights").setItems(labels, (dialog, which) -> {
            long selected = durations[which];
            if (selected == -1) {
                java.util.Calendar morning = java.util.Calendar.getInstance();
                morning.set(java.util.Calendar.HOUR_OF_DAY, 7); morning.set(java.util.Calendar.MINUTE, 0);
                morning.set(java.util.Calendar.SECOND, 0); morning.set(java.util.Calendar.MILLISECOND, 0);
                if (morning.getTimeInMillis() <= System.currentTimeMillis()) morning.add(java.util.Calendar.DAY_OF_YEAR, 1);
                saveValue("pauseUntil", morning.getTimeInMillis()); return;
            }
            saveValue("pauseUntil", selected == 0 || selected == Long.MAX_VALUE
                    ? selected : System.currentTimeMillis() + selected);
        }).setNegativeButton("Cancel", null).show();
    }

    private void categoryPause() {
        JSONArray paused = PixelLightStore.load(activity).optJSONArray("pausedCategories");
        boolean[] selected = new boolean[CATEGORY_IDS.length];
        for (int i = 0; i < selected.length; i++) selected[i] = contains(paused, CATEGORY_IDS[i]);
        new AlertDialog.Builder(activity).setTitle("Pause categories")
                .setMultiChoiceItems(CATEGORY_LABELS, selected, (dialog, which, checked) -> selected[which] = checked)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                    JSONArray result = new JSONArray();
                    for (int i = 0; i < selected.length; i++) if (selected[i]) result.put(CATEGORY_IDS[i]);
                    saveValue("pausedCategories", result);
                }).show();
    }

    private void priority() {
        JSONObject config = PixelLightStore.load(activity);
        JSONArray current = config.optJSONArray("priority");
        List<String> order = new ArrayList<>();
        if (current != null) for (int i = 0; i < current.length(); i++) {
            String id = current.optString(i);
            if (knownCategory(id) && !order.contains(id)) order.add(id);
        }
        for (String id : new String[]{"notifications", "low_battery", "dnd", "charging"}) if (!order.contains(id)) order.add(id);
        LinearLayout content = column();
        content.addView(text("Highest priority is at the top. Calls and privacy guards retain their safety precedence.", 13));
        LinearLayout list = column();
        content.addView(list);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < order.size(); i++) {
                final int index = i;
                LinearLayout row = row();
                row.addView(text(category(order.get(i)), 14), new LinearLayout.LayoutParams(0, -2, 1));
                Button up = button("↑", () -> { Collections.swap(order, index, index - 1); render[0].run(); });
                Button down = button("↓", () -> { Collections.swap(order, index, index + 1); render[0].run(); });
                up.setEnabled(i > 0); down.setEnabled(i < order.size() - 1);
                up.setContentDescription("Move " + category(order.get(i)) + " up");
                down.setContentDescription("Move " + category(order.get(i)) + " down");
                row.addView(up); row.addView(down); list.addView(row);
            }
        };
        render[0].run();
        new AlertDialog.Builder(activity).setTitle("Indicator priority").setView(scroll(content))
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                    JSONArray result = new JSONArray(); for (String id : order) result.put(id);
                    saveValue("priority", result);
                }).show();
    }

    private void restore() {
        new AlertDialog.Builder(activity).setTitle("Disable and restore Google settings?")
                .setMessage("Stop Vox effects, release the light and restore the stock settings Vox "
                        + "changed for this installation. If another app changed a setting, Vox reports "
                        + "the conflict instead of overwriting it. Your lighting choices remain saved.")
                .setNegativeButton("Cancel", null).setPositiveButton("Restore", (dialog, which) -> {
                    PixelLightRuntime.restoreStock(activity); refresh();
                }).show();
    }

    private void rules() {
        JSONObject config = PixelLightStore.load(activity);
        JSONArray rules = config.optJSONArray("rules");
        List<JSONObject> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        labels.add("Add a text rule");
        labels.add("Choose an observed person or conversation");
        labels.add("Add a contact or favourites rule");
        if (rules != null) for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            entries.add(rule);
            labels.add(ruleLabel(rule));
        }
        new AlertDialog.Builder(activity).setTitle("Text and conversation rules")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) textRule(null);
                    else if (which == 1) observedRule();
                    else if (which == 2) contactRuleMenu();
                    else editRule(entries.get(which - 3));
                }).setNegativeButton("Close", null).show();
    }

    private void textRule(JSONObject existing) {
        JSONObject rule = copy(existing);
        if (existing == null) { put(rule, "id", UUID.randomUUID().toString()); put(rule, "kind", "text"); }
        Form form = ruleForm("Text rule", rule);
        form.packageChoice("pkg", "Match notifications from", false);
        form.choice("match", "Match field", new String[]{"title", "text"}, new String[]{"Title", "Message text"}, "text", false);
        form.choice("operator", "Matching", new String[]{"exact", "contains"}, new String[]{"Exact text", "Contains text"}, "contains", false);
        form.string("value", "Text to match (case-insensitive)", "", 500);
        form.note("Text is evaluated locally. Choose an exact package so another app cannot accidentally "
                + "match the rule. An Off rule suppresses matching alerts; it does not hide Android notifications.");
        form.validator = changed -> changed.optString("pkg").trim().isEmpty() || changed.optString("value").isEmpty()
                ? "Enter the app package and text to match." : null;
        finishRuleForm(form, existing != null);
    }

    private void observedRule() {
        JSONArray observed = PixelLightRuntime.observed(activity);
        List<JSONObject> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; observed != null && i < observed.length(); i++) {
            JSONObject item = observed.optJSONObject(i);
            if (item == null || item.optString("identity").isEmpty()) continue;
            entries.add(item);
            labels.add(item.optString("label", "Observed conversation") + "\n" + item.optString("pkg")
                    + " · " + item.optString("kind", "person"));
        }
        if (entries.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle("No stable identities observed yet")
                    .setMessage("With Pixel light controls enabled, grant notification access, then receive a notification containing an Android "
                            + "Person URI/key or conversation shortcut. Vox uses the exact observed identifier; "
                            + "it does not guess identity from a display name.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Choose exact observed identity")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    JSONObject item = entries.get(which);
                    JSONObject rule = new JSONObject();
                    put(rule, "id", UUID.randomUUID().toString());
                    put(rule, "kind", "contact".equals(item.optString("kind")) ? "contact" : "person");
                    put(rule, "pkg", item.optString("pkg"));
                    put(rule, "userId", item.optInt("userId", 0));
                    put(rule, "identity", item.optString("identity"));
                    Form form = ruleForm(item.optString("label", "Observed identity"), rule);
                    form.note("Matches only this exact identifier, app and Android user. Display names "
                            + "are labels, not identity links. This choice is never merged with another person.");
                    finishRuleForm(form, false);
                }).setNegativeButton("Cancel", null).show();
    }

    private void contactRuleMenu() {
        if (activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            new AlertDialog.Builder(activity).setTitle("Optional contacts access")
                    .setMessage("Contacts access lets Vox match exact contact URIs and favourites locally. "
                            + "It does not merge people or upload your contacts. You can use observed "
                            + "conversation rules without this permission.")
                    .setPositiveButton("Grant contacts access", (dialog, which) ->
                            activity.requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQUEST_CONTACTS))
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Contact rule")
                .setItems(new String[]{"Choose a contact", "Favourite contacts"}, (dialog, which) -> {
                    if (which == 0) chooseContact(); else contactRule("", "Favourite contacts");
                }).setNegativeButton("Cancel", null).show();
    }

    private void chooseContact() {
        if (closed) return;
        worker.submit(() -> {
            List<String> names = new ArrayList<>();
            List<String> identities = new ArrayList<>();
            boolean limited = false;
            try (Cursor contacts = activity.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                    new String[]{ContactsContract.Contacts._ID, ContactsContract.Contacts.LOOKUP_KEY,
                            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY}, null, null,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " COLLATE LOCALIZED ASC")) {
                if (contacts != null) while (contacts.moveToNext()) {
                    if (names.size() == 2000) { limited = true; break; }
                    String lookup = contacts.getString(1);
                    if (lookup == null || lookup.isEmpty()) continue;
                    android.net.Uri uri = ContactsContract.Contacts.getLookupUri(contacts.getLong(0), lookup);
                    if (uri == null) continue;
                    names.add(contacts.isNull(2) ? "Unnamed contact" : contacts.getString(2));
                    identities.add(uri.toString());
                }
            } catch (RuntimeException unavailable) {
                activity.runOnUiThread(() -> message("Contacts are unavailable. Check the Contacts permission."));
                return;
            }
            final boolean truncated = limited;
            activity.runOnUiThread(() -> {
                if (closed || activity.isFinishing()) return;
                if (names.isEmpty()) { message("No contacts with stable identifiers were found."); return; }
                new AlertDialog.Builder(activity).setTitle(truncated ? "Choose contact (first 2,000)" : "Choose a contact")
                        .setItems(names.toArray(new String[0]), (dialog, which) ->
                                contactRule(identities.get(which), names.get(which)))
                        .setNegativeButton("Cancel", null).show();
            });
        });
    }

    private void contactRule(String identity, String label) {
        JSONObject rule = new JSONObject();
        put(rule, "id", UUID.randomUUID().toString());
        put(rule, "kind", identity.isEmpty() ? "favourite" : "contact");
        put(rule, "userId", android.os.Process.myUid() / 100000);
        if (!identity.isEmpty()) put(rule, "identity", identity);
        Form form = ruleForm(label, rule);
        form.packageChoice("pkg", "Match notifications from", true);
        form.note("Matches exact contact identifiers supplied by notifications. A matching display name "
                + "alone never links a notification to a contact. Favourites are read locally when matching.");
        finishRuleForm(form, false);
    }

    private void editRule(JSONObject rule) {
        if ("text".equals(rule.optString("kind"))) { textRule(rule); return; }
        Form form = ruleForm(ruleLabel(rule), copy(rule));
        form.note("Identity: " + rule.optString("kind") + " · " + rule.optString("pkg")
                + ". This editor preserves the exact saved identity.");
        finishRuleForm(form, true);
    }

    private Form ruleForm(String title, JSONObject rule) {
        Form form = new Form(title, rule);
        form.flag("enabled", "Enable this rule", true);
        form.flag("off", "Suppress matching lights", false);
        form.pattern("pattern", "Rule pattern", "pulse");
        form.color("color", "Rule colour", 0x80bfff);
        form.range("brightness", "Rule brightness", 0, 100, PixelLightStore.load(activity).optInt("brightness", 90), "%");
        form.effectSpeed("speed", "Rule effect speed");
        form.flag("announce", "Announce matching app patterns in split and one-LED modes", PixelLightStore.load(activity).optBoolean("announce"));
        form.flag("respectQuiet", "Respect global quiet hours", true);
        form.flag("respectDnd", "Respect Do Not Disturb for this rule", PixelLightStore.load(activity).optBoolean("respectDnd", true));
        form.flag("faceDownOnly", "Only light this rule while face down", false);
        form.schedule("quiet", "Additional quiet hours");
        return form;
    }

    private void finishRuleForm(Form form, boolean existing) {
        form.committer = this::saveRule;
        if (existing) form.extra("Delete this rule", () -> {
            JSONObject config = PixelLightStore.load(activity);
            JSONArray updated = new JSONArray();
            JSONArray rules = config.optJSONArray("rules");
            for (int i = 0; rules != null && i < rules.length(); i++) {
                JSONObject rule = rules.optJSONObject(i);
                if (rule != null && !form.value.optString("id").equals(rule.optString("id"))) updated.put(rule);
            }
            put(config, "rules", updated);
            if (save(config) && form.dialog != null) form.dialog.dismiss();
        });
        form.show();
    }

    private boolean saveRule(JSONObject changed) {
        JSONObject config = PixelLightStore.load(activity);
        JSONArray result = new JSONArray();
        JSONArray old = config.optJSONArray("rules");
        boolean replaced = false;
        for (int i = 0; old != null && i < old.length(); i++) {
            JSONObject rule = old.optJSONObject(i);
            if (rule == null) continue;
            if (changed.optString("id").equals(rule.optString("id"))) { result.put(changed); replaced = true; }
            else result.put(rule);
        }
        if (!replaced) result.put(changed);
        put(config, "rules", result); return save(config);
    }

    private String ruleLabel(JSONObject rule) {
        String kind = rule.optString("kind", "rule");
        String detail = "text".equals(kind) ? rule.optString("match", "text") + " "
                + rule.optString("operator", "contains") + " “" + clipped(rule.optString("value"), 48) + "”"
                : "favourite".equals(kind) ? "Favourite contacts"
                : "call_default".equals(kind) ? "Default calls" : "Exact " + kind;
        return (rule.optBoolean("enabled", true) ? "" : "Off · ") + detail
                + (rule.optString("pkg").isEmpty() ? "" : "\n" + rule.optString("pkg"));
    }

    private void diagnostics() {
        JSONObject config = PixelLightStore.load(activity);
        JSONObject probe = PixelLightStore.probe(activity);
        StringBuilder report = new StringBuilder("Vox Pixel light diagnostics\n")
                .append("Vox version: ").append(appVersion()).append('\n')
                .append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("\nAndroid ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT)
                .append("\nAccess: ").append(config.optString("access", "root"))
                .append("\nEnabled: ").append(config.optBoolean("enabled"))
                .append("\nLast controller status: ").append(PixelLightStore.status(activity))
                .append("\nAlert screen-off-only: ").append(config.optBoolean("screenOffOnly", true))
                .append("\nCurrently interactive: ").append(interactive())
                .append("\nEnabled notification apps: ").append(enabledApps(config))
                .append("\nLocal notification access: ").append(notificationAccessGranted())
                .append("\nCamera mode: ").append(config.optString("cameraMode", "suppress_rear"))
                .append("\nLast capability check (cached): ")
                .append(probe.length() == 0 ? "not checked" : safeStatus(probe.optString("status", "unknown")));
        JSONObject ambient = config.optJSONObject("ambient");
        report.append("\nAmbient enabled: ").append(ambient != null && ambient.optBoolean("enabled"))
                .append("\nAmbient pattern: ").append(ambient == null ? "solid" : safeStatus(ambient.optString("pattern", "solid")))
                .append("\nAmbient brightness: ").append(ambient == null ? 90 : ambient.optInt("brightness", 90)).append('%');
        if (probe.optLong("checkedAt") > 0) report.append("\nCapability checked at: ").append(time(probe.optLong("checkedAt")));
        appendRuntimeSnapshot(report, PixelLightRuntime.diagnostics(activity));
        report.append("\n\nConfigured apps and private notification/contact identities are omitted. "
                + "Capability checks and controller snapshots are labelled separately. Effect submission "
                + "does not verify physical light output or power use.");
        JSONObject detectors = probe.optJSONObject("detectors");
        if (detectors != null) report.append('\n').append(detectorSummary(detectors));
        TextView view = text(report.toString(), 13); view.setTextIsSelectable(true);
        new AlertDialog.Builder(activity).setTitle("Sanitized diagnostics").setView(scroll(view))
                .setNegativeButton("Close", null).setPositiveButton("Share report", (dialog, which) -> {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Vox Pixel light diagnostics")
                            .putExtra(Intent.EXTRA_TEXT, report.toString());
                    try { activity.startActivity(Intent.createChooser(send, "Share Pixel light report")); }
                    catch (RuntimeException unavailable) { message("No app can share this report."); }
                }).show();
    }

    private void licenses() {
        String[] labels = {"Component notices and source links", "libsu 6.0.0 — Apache 2.0",
                "Shizuku 13.1.5 — MIT", "AndroidX annotations — Apache 2.0",
                "Java API support — GPL 2 with Classpath Exception", "OpenJDK additional license information",
                "OpenJDK assembly exception", "Desugaring build configuration — BSD 3-Clause"};
        String[] files = {"NOTICE.txt", "libsu-6.0.0-LICENSE.txt", "shizuku-13.1.5-LICENSE.txt",
                "androidx-annotation-APACHE-2.0.txt", "desugar-jdk-libs-2.1.5-LICENSE.txt",
                "desugar-jdk-libs-ADDITIONAL-LICENSE-INFO.txt", "desugar-jdk-libs-ASSEMBLY-EXCEPTION.txt",
                "desugar-configuration-R8-LICENSE.txt"};
        new AlertDialog.Builder(activity).setTitle("Open-source licenses")
                .setItems(labels, (dialog, which) -> {
                    StringBuilder content = new StringBuilder();
                    try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                            activity.getAssets().open("pixel-light-licenses/" + files[which]), java.nio.charset.StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (content.length() + line.length() > 256_000) throw new java.io.IOException("License exceeds bound");
                            content.append(line).append('\n');
                        }
                    } catch (java.io.IOException unavailable) { message("The packaged license could not be read."); return; }
                    TextView license = text(content.toString(), 12); license.setTextIsSelectable(true);
                    new AlertDialog.Builder(activity).setTitle(labels[which]).setView(scroll(license))
                            .setPositiveButton("Close", null).show();
                }).setNegativeButton("Close", null).show();
    }

    private interface AppResult { void accept(List<AppChoice> apps); }
    private void loadApps(AppResult result) {
        if (closed) return;
        message("Loading launcher and observed notification apps…");
        worker.submit(() -> {
            Map<String, AppChoice> choices = new LinkedHashMap<>();
            PackageManager manager = activity.getPackageManager();
            try {
                Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                for (ResolveInfo entry : manager.queryIntentActivities(launcher, 0)) {
                    if (entry.activityInfo != null) addApp(choices, manager, entry.activityInfo.packageName);
                }
                JSONObject selected = object(PixelLightStore.load(activity), "apps");
                java.util.Iterator<String> keys = selected.keys();
                while (keys.hasNext()) addApp(choices, manager, keys.next());
                JSONArray observed = PixelLightRuntime.observed(activity);
                for (int i = 0; observed != null && i < observed.length(); i++) {
                    JSONObject entry = observed.optJSONObject(i);
                    if (entry != null) addApp(choices, manager, entry.optString("pkg"));
                }
            } catch (RuntimeException unavailable) {
                activity.runOnUiThread(() -> { if (!closed) message("Some app choices are unavailable."); });
            }
            List<AppChoice> apps = new ArrayList<>(choices.values());
            apps.sort(Comparator.comparing(app -> app.label.toLowerCase(Locale.ROOT)));
            activity.runOnUiThread(() -> { if (!closed && !activity.isFinishing()) result.accept(apps); });
        });
    }

    private void addApp(Map<String, AppChoice> choices, PackageManager manager, String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(activity.getPackageName()) || choices.containsKey(pkg)) return;
        String label = pkg;
        try {
            ApplicationInfo info = manager.getApplicationInfo(pkg, 0);
            label = manager.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException ignored) { }
        choices.put(pkg, new AppChoice(pkg, label));
    }

    private static final class AppChoice {
        final String pkg, label;
        AppChoice(String pkg, String label) { this.pkg = pkg; this.label = label; }
    }

    private interface ReadValue { Object read() throws Exception; }
    private interface Commit { boolean accept(JSONObject value); }
    private interface Validate { String error(JSONObject value); }
    private static final class Binding {
        final String path; final ReadValue read;
        Binding(String path, ReadValue read) { this.path = path; this.read = read; }
    }

    /** Human-labelled form; only edited keys are merged into current global settings. */
    private final class Form {
        final String title;
        final JSONObject value;
        final LinearLayout body = column();
        final List<Binding> bindings = new ArrayList<>();
        final List<Button> extras = new ArrayList<>();
        Commit committer;
        Validate validator;
        AlertDialog dialog;
        PixelLightPreview preview;

        Form(String title, JSONObject value) { this.title = title; this.value = copy(value); }

        void flag(String path, String label, boolean fallback) {
            Switch input = toggle(label);
            Object saved = at(value, path);
            input.setChecked(saved instanceof Boolean ? (Boolean) saved : fallback);
            body.addView(input);
            bindings.add(new Binding(path, input::isChecked));
        }

        void string(String path, String label, String fallback, int max) {
            body.addView(text(label, 14));
            EditText input = new EditText(activity);
            input.setSingleLine(true); input.setTextColor(Color.WHITE);
            input.setText(String.valueOf(at(value, path) == null ? fallback : at(value, path)));
            input.setContentDescription(label); body.addView(input);
            bindings.add(new Binding(path, () -> {
                String selected = input.getText().toString();
                if (selected.length() > max) throw new IllegalArgumentException(label + " is too long.");
                return selected;
            }));
        }

        void packageChoice(String path, String label, boolean allowAny) {
            body.addView(text(label, 14));
            Spinner input = new Spinner(activity);
            input.setContentDescription(label); body.addView(input);
            List<String> packages = new ArrayList<>();
            String old = at(value, path) == null ? "" : String.valueOf(at(value, path));
            packages.add(old);
            input.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
                    new String[]{old.isEmpty() ? "Loading apps…" : old}));
            loadApps(items -> {
                List<String> labels = new ArrayList<>(); packages.clear();
                if (allowAny) { packages.add(""); labels.add("Any selected app"); }
                boolean found = old.isEmpty();
                for (AppChoice app : items) {
                    packages.add(app.pkg); labels.add(app.label + " · " + app.pkg);
                    if (old.equals(app.pkg)) found = true;
                }
                if (!found) { packages.add(old); labels.add(old + " (saved app)"); }
                if (packages.isEmpty()) { packages.add(""); labels.add("No apps available"); }
                ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); input.setAdapter(adapter);
                int index = packages.indexOf(old); input.setSelection(index < 0 ? 0 : index);
            });
            bindings.add(new Binding(path, () -> {
                String selected = packages.get(Math.max(0, input.getSelectedItemPosition()));
                if (!allowAny && selected.isEmpty()) throw new IllegalArgumentException("Choose an app.");
                return selected;
            }));
        }

        void number(String path, String label, int min, int max, int fallback) {
            body.addView(text(label, 14));
            EditText input = new EditText(activity);
            input.setSingleLine(true); input.setTextColor(Color.WHITE);
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            Object saved = at(value, path);
            input.setText(String.valueOf(saved instanceof Number ? ((Number) saved).intValue() : fallback));
            input.setContentDescription(label); body.addView(input);
            bindings.add(new Binding(path, () -> {
                int selected;
                try { selected = Integer.parseInt(input.getText().toString().trim()); }
                catch (NumberFormatException invalid) { throw new IllegalArgumentException(label + ": enter a whole number."); }
                if (selected < min || selected > max) throw new IllegalArgumentException(label + ": use " + min + "–" + max + ".");
                return selected;
            }));
        }

        void color(String path, String label, int fallback) {
            body.addView(text(label + " (#RRGGBB)", 14));
            EditText input = new EditText(activity);
            Object saved = at(value, path);
            input.setSingleLine(true); input.setTextColor(Color.WHITE);
            input.setText(String.format(Locale.ROOT, "#%06X", (saved instanceof Number ? ((Number) saved).intValue() : fallback) & 0xffffff));
            input.setContentDescription(label + ", six-digit hexadecimal colour"); body.addView(input);
            bindings.add(new Binding(path, () -> {
                String selected = input.getText().toString().trim();
                if (!selected.matches("#?[0-9a-fA-F]{6}")) throw new IllegalArgumentException(label + ": use a six-digit colour, such as #80BFFF.");
                return Integer.parseInt(selected.replace("#", ""), 16);
            }));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updatePreview(); }
                @Override public void afterTextChanged(Editable s) { }
            });
        }

        void range(String path, String label, int min, int max, int fallback, String unit) {
            Object saved = at(value, path);
            int initial = saved instanceof Number ? ((Number) saved).intValue() : fallback;
            TextView heading = text(label + ": " + initial + unit, 14); body.addView(heading);
            SeekBar input = new SeekBar(activity); input.setMax(max - min);
            input.setProgress(Math.max(0, Math.min(max - min, initial - min)));
            input.setContentDescription(label); body.addView(input);
            input.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) { heading.setText(label + ": " + (min + progress) + unit); updatePreview(); }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            bindings.add(new Binding(path, () -> min + input.getProgress()));
        }

        void choice(String path, String label, String[] ids, String[] labels, String fallback, boolean numeric) {
            body.addView(text(label, 14));
            Spinner input = new Spinner(activity);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); input.setAdapter(adapter);
            Object saved = at(value, path);
            String selected = saved == null ? fallback : String.valueOf(saved);
            int index = 0;
            for (int i = 0; i < ids.length; i++) {
                if (ids[i].equals(selected) || numeric && numberEquals(ids[i], selected)) { index = i; break; }
            }
            input.setSelection(index); input.setContentDescription(label); body.addView(input);
            bindings.add(new Binding(path, () -> numeric ? Double.parseDouble(ids[input.getSelectedItemPosition()]) : ids[input.getSelectedItemPosition()]));
            input.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { updatePreview(); }
                @Override public void onNothingSelected(AdapterView<?> parent) { }
            });
        }

        void pattern(String path, String label, String fallback) {
            String[] labels = new String[PATTERNS.length];
            for (int i = 0; i < labels.length; i++) labels[i] = PixelLightEffects.label(PATTERNS[i]);
            choice(path, label, PATTERNS, labels, fallback, false);
        }

        void effectSpeed(String path, String label) {
            choice(path, label, new String[]{"0.25", "0.5", "1", "1.5", "2", "4"},
                    new String[]{"Quarter speed", "Half speed", "Normal", "1.5×", "2×", "4×"}, "1", true);
        }

        void preview() {
            note("On-screen simulation: eight numbered LEDs, using an example colour for icon and wallpaper "
                    + "modes. Actual LED order and firmware timing need the physical test.");
            preview = new PixelLightPreview(activity);
            body.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));
            SeekBar timeline = new SeekBar(activity); timeline.setMax(100); timeline.setProgress(25);
            timeline.setContentDescription("On-screen preview timeline"); body.addView(timeline);
            timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) { preview.setFraction(progress / 100f); }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            updatePreview();
        }

        private void updatePreview() {
            if (preview == null) return;
            JSONObject draft = copy(value);
            try {
                for (Binding binding : bindings) setPath(draft, binding.path, binding.read.read());
                String pattern = draft.optString("defaultPattern", "pulse");
                preview.setEffect(pattern, draft.optInt("defaultColor", 0x80bfff), draft.optInt("brightness", 90), draft.optDouble("speed", 1),
                        "rainbow".equals(draft.optString("defaultColorMode")));
            } catch (Exception editing) { /* Keep the last valid drawing while a colour is being typed. */ }
        }

        void schedule(String path, String label) {
            flag(path + ".enabled", label + " enabled", false);
            body.addView(text(label + " weekdays", 14));
            Object existing = at(value, path + ".days");
            JSONArray old = existing instanceof JSONArray ? (JSONArray) existing : null;
            boolean[] selected = new boolean[7];
            for (int i = 0; i < 7; i++) selected[i] = old == null || contains(old, i + 1);
            Button days = button(daySummary(selected), () -> { });
            days.setOnClickListener(view -> {
                boolean[] draft = selected.clone();
                new AlertDialog.Builder(activity).setTitle(label + " weekdays")
                        .setMultiChoiceItems(WEEKDAYS, draft, (whichDialog, which, checked) -> draft[which] = checked)
                        .setPositiveButton("Done", (whichDialog, which) -> {
                            System.arraycopy(draft, 0, selected, 0, 7); days.setText(daySummary(selected));
                        }).setNegativeButton("Cancel", null).show();
            });
            days.setContentDescription(label + " weekdays, choose days"); body.addView(days);
            bindings.add(new Binding(path + ".days", () -> {
                JSONArray result = new JSONArray();
                for (int i = 0; i < 7; i++) if (selected[i]) result.put(i + 1);
                if (result.length() == 0) throw new IllegalArgumentException(label + ": choose at least one weekday.");
                return result;
            }));
            time(path + ".start", label + " starts (24-hour HH:mm)", "22:00");
            time(path + ".end", label + " ends (24-hour HH:mm)", "07:00");
        }

        void time(String path, String label, String fallback) {
            body.addView(text(label, 14));
            EditText input = new EditText(activity); input.setSingleLine(true); input.setTextColor(Color.WHITE);
            input.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
            input.setText(at(value, path) == null ? fallback : String.valueOf(at(value, path)));
            input.setContentDescription(label); body.addView(input);
            bindings.add(new Binding(path, () -> {
                String selected = input.getText().toString().trim();
                if (!selected.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) throw new IllegalArgumentException(label + ": enter a time such as 22:00.");
                return selected;
            }));
        }

        void note(String message) { body.addView(text(message, 12)); }
        void extra(String label, Runnable action) { extras.add(button(label, action)); }

        void show() {
            for (Button extra : extras) body.addView(extra);
            dialog = new AlertDialog.Builder(activity).setTitle(title).setView(scroll(body))
                    .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (commit()) dialog.dismiss();
            }));
            dialog.show();
        }

        boolean commit() {
            try {
                JSONObject result = committer == null ? PixelLightStore.load(activity) : copy(value);
                for (Binding binding : bindings) setPath(result, binding.path, binding.read.read());
                if (validator != null) {
                    String error = validator.error(result);
                    if (error != null) throw new IllegalArgumentException(error);
                }
                return committer == null ? save(result) : committer.accept(result);
            } catch (Exception invalid) {
                message(invalid.getMessage() == null ? "These settings could not be saved." : invalid.getMessage());
                return false;
            }
        }
    }

    private void saveValue(String key, Object value) {
        JSONObject config = PixelLightStore.load(activity); put(config, key, value); save(config);
    }

    private boolean save(JSONObject config) {
        try { PixelLightStore.save(activity, config); PixelLightRuntime.reconcile(activity); refresh(); return true; }
        catch (RuntimeException invalid) { message(invalid.getMessage() == null ? "Lighting settings could not be saved." : invalid.getMessage()); return false; }
    }

    private static JSONObject object(JSONObject parent, String key) {
        JSONObject value = parent.optJSONObject(key);
        if (value == null) { value = new JSONObject(); put(parent, key, value); }
        return value;
    }
    private static JSONObject copy(JSONObject value) {
        try { return value == null ? new JSONObject() : new JSONObject(value.toString()); }
        catch (Exception invalid) { return new JSONObject(); }
    }
    private static void put(JSONObject value, String key, Object item) {
        try { value.put(key, item); } catch (Exception invalid) { throw new IllegalArgumentException("Invalid lighting setting."); }
    }
    private static Object at(JSONObject object, String path) {
        String[] parts = path.split("\\."); JSONObject parent = object;
        for (int i = 0; i < parts.length - 1; i++) {
            parent = parent.optJSONObject(parts[i]); if (parent == null) return null;
        }
        Object value = parent.opt(parts[parts.length - 1]); return value == JSONObject.NULL ? null : value;
    }
    private static void setPath(JSONObject target, String path, Object item) {
        String[] parts = path.split("\\."); JSONObject parent = target;
        for (int i = 0; i < parts.length - 1; i++) parent = object(parent, parts[i]);
        put(parent, parts[parts.length - 1], item);
    }
    private static boolean contains(JSONArray array, Object item) {
        if (array != null) for (int i = 0; i < array.length(); i++) if (String.valueOf(item).equals(String.valueOf(array.opt(i)))) return true;
        return false;
    }
    private static boolean numberEquals(String first, String second) {
        try { return Double.compare(Double.parseDouble(first), Double.parseDouble(second)) == 0; }
        catch (NumberFormatException invalid) { return false; }
    }
    private boolean interactive() {
        PowerManager power = (PowerManager) activity.getSystemService(Activity.POWER_SERVICE);
        return power != null && power.isInteractive();
    }
    private boolean notificationAccessGranted() {
        NotificationManager notifications = (NotificationManager) activity.getSystemService(Activity.NOTIFICATION_SERVICE);
        try {
            return notifications != null && notifications.isNotificationListenerAccessGranted(
                    new ComponentName(activity, RedMagicNotificationListener.class));
        } catch (RuntimeException unavailable) { return false; }
    }
    private String appVersion() {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException unavailable) { return "unavailable"; }
    }
    private static int enabledApps(JSONObject config) {
        JSONObject apps = config.optJSONObject("apps");
        if (apps == null) return 0;
        int count = 0;
        for (java.util.Iterator<String> keys = apps.keys(); keys.hasNext();) {
            JSONObject app = apps.optJSONObject(keys.next());
            if (app != null && app.optBoolean("enabled", true)) count++;
        }
        return count;
    }
    private static String controllerSummary(JSONObject snapshot) {
        if (snapshot == null || snapshot.optLong("updatedAt") <= 0)
            return "Controller: no runtime snapshot yet. The master switch shows the saved choice.";
        return "Controller snapshot: " + time(snapshot.optLong("updatedAt"))
                + "\nService " + (snapshot.optBoolean("serviceAttached") ? "running" : "not attached")
                + " · Helper " + (snapshot.optBoolean("connected") ? "connected" : "disconnected")
                + " · Light session " + (snapshot.optBoolean("session") ? "open" : "closed")
                + "\nScreen/power monitoring " + (snapshot.optBoolean("watchers") ? "active" : "inactive")
                + " · " + snapshot.optInt("pendingCount") + " pending events";
    }
    private static void appendRuntimeSnapshot(StringBuilder report, JSONObject snapshot) {
        if (snapshot == null || snapshot.optLong("updatedAt") <= 0) {
            report.append("\nController snapshot: not available"); return;
        }
        report.append("\nController snapshot at: ").append(time(snapshot.optLong("updatedAt")));
        for (String key : new String[]{"serviceAttached", "connected", "session", "watchers", "ambientActive", "ambientFallbackQueued", "hardwareStopUncertain"})
            report.append('\n').append(human(key)).append(": ").append(snapshot.optBoolean(key));
        report.append("\nPending event count: ").append(snapshot.optInt("pendingCount"));
        for (String key : new String[]{"lastApplyAt", "lastStopAt", "nextEvaluationAt", "budgetRestUntil", "ambientPolicyAlarmAt"})
            report.append('\n').append(human(key)).append(": ").append(time(snapshot.optLong(key)));
        Object apply = snapshot.opt("lastApplyResult");
        String result = apply instanceof String ? safeStatus((String) apply)
                : apply instanceof Boolean ? apply.toString() : "not available";
        report.append("\nLast effect submission result: ").append(result);
        long remaining = snapshot.optLong("budgetRemainingMs", -1);
        report.append("\nAlert lighting budget remaining: ").append(remaining < 0 ? "unknown" : remaining / 1000 + " seconds");
    }
    private static String time(long at) {
        if (at <= 0) return "none";
        if (at == Long.MAX_VALUE) return "indefinite";
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(at);
    }
    private static String safeStatus(String status) {
        return clipped(status == null || status.isEmpty() ? "unknown" : status.replaceAll("[\\p{Cntrl}]", " "), 240);
    }
    private static String detectorSummary(JSONObject detectors) {
        StringBuilder text = new StringBuilder("Optional detectors: ");
        for (String name : new String[]{"camera", "microphone", "gemini"}) {
            if (!"camera".equals(name)) text.append(" · ");
            JSONObject value = detectors.optJSONObject(name);
            text.append("gemini".equals(name) ? "Gemini" : human(name)).append(": ")
                    .append(value == null ? "not checked" : !value.optBoolean("available") ? "unavailable"
                            : "access available");
        }
        return text.toString();
    }
    private static String human(String text) {
        String value = text.replace('_', ' ').replaceAll("([a-z0-9])([A-Z])", "$1 $2");
        return value.isEmpty() ? value : value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1);
    }
    private static String clipped(String value, int max) { return value.length() <= max ? value : value.substring(0, max) + "…"; }
    private static String daySummary(boolean[] selected) {
        int count = 0; for (boolean value : selected) if (value) count++;
        return count == 7 ? "Every day" : count + " days selected";
    }
    private static boolean knownCategory(String id) { for (String known : CATEGORY_IDS) if (known.equals(id)) return true; return false; }
    private static String category(String id) { for (int i = 0; i < CATEGORY_IDS.length; i++) if (CATEGORY_IDS[i].equals(id)) return CATEGORY_LABELS[i]; return human(id); }
    private LinearLayout column() { LinearLayout layout = new LinearLayout(activity); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private LinearLayout row() { LinearLayout layout = new LinearLayout(activity); layout.setOrientation(LinearLayout.HORIZONTAL); return layout; }
    private ScrollView scroll(View content) { ScrollView scroll = new ScrollView(activity); scroll.setPadding(dp(16), dp(8), dp(16), dp(8)); scroll.addView(content); return scroll; }
    private TextView text(String value, int size) { TextView text = new TextView(activity); text.setText(value); text.setTextColor(Color.rgb(210, 219, 225)); text.setTextSize(size); text.setPadding(0, dp(6), 0, dp(6)); return text; }
    private Switch toggle(String label) { Switch value = new Switch(activity); value.setText(label); value.setTextColor(Color.WHITE); value.setTextSize(15); value.setPadding(0, dp(7), 0, dp(7)); return value; }
    private Button button(String label, Runnable action) { Button button = new Button(activity); button.setText(label); button.setAllCaps(false); button.setOnClickListener(view -> { if (!closed) action.run(); }); return button; }
    private void message(String value) { if (!closed) Toast.makeText(activity, value, Toast.LENGTH_LONG).show(); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
}
