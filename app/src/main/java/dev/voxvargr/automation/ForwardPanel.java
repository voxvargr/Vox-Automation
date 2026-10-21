package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Color;
import android.os.Build;
import android.provider.Settings;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Programmatic views match the existing app. Network work never runs on the UI thread. */
final class ForwardPanel {
    private final Activity activity;
    private final ForwardRuntime runtime;
    private final Forwarding forwarding;
    private final android.content.SharedPreferences prefs;
    private final ExecutorService work =
        Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-setup"));
    private final LinearLayout root;
    private LinearLayout roleControls;
    private TextView connection, forwardStatus;
    private Button modeButton;
    ForwardPanel(Activity a) {
        activity = a;
        runtime = ForwardRuntime.get(a);
        forwarding = Forwarding.get(a);
        prefs = AutomationPrefs.get(a);
        root = column();
        root.setPadding(12, 16, 12, 16);
        root.addView(label("Private device connection", 20));
        connection = label("", 14);
        root.addView(connection);
        root.addView(action("Sign in / connection status", this::login));
        root.addView(action("Vox device name", this::rename));
        root.addView(label("Notification forwarding", 20));
        Switch enabled =
            toggle("Notification forwarding", prefs.getBoolean(Forwarding.ENABLED, false));
        enabled.setOnCheckedChangeListener((button, value) -> {
            if (value && Build.VERSION.SDK_INT < 26) {
                enabled.setChecked(false);
                message("Networking requires Android 8 or newer.");
                return;
            }
            prefs.edit().putBoolean(Forwarding.ENABLED, value).apply();
            changed(value ? "enabled" : "disabled");
        });
        root.addView(enabled);
        modeButton = action("Mode: " + modeLabel(), this::chooseMode);
        root.addView(modeButton);
        roleControls = column();
        root.addView(roleControls);
        buildRole();
        forwardStatus = label("", 14);
        root.addView(forwardStatus);
        root.addView(action("Notification history and pending items", this::history));
        root.addView(action("Clear delivered notification history",
            ()
                -> new AlertDialog.Builder(activity)
                       .setMessage("Clear completed notification records? Pending events and "
                                   + "duplicate protection remain.")
                       .setPositiveButton("Clear", (d, w) -> background(() -> {
                           forwarding.clearHistory();
                           return null;
                       }))
                       .setNegativeButton("Cancel", null)
                       .show()));
        root.addView(action("Connection test", this::test));
        root.addView(action("Diagnostics", this::diagnostics));
        root.addView(FileTransfers.get(a).createPanel(a));
        refresh();
    }
    LinearLayout view() {
        return root;
    }
    void refresh() {
        connection.setText(runtime.status());
        forwardStatus.setText(forwarding.status());
    }
    void destroy() {
        work.shutdown();
    }
    private String modeLabel() {
        String mode = prefs.getString(Forwarding.MODE, "");
        return mode.isEmpty() ? "Choose Sender or Receiver" : mode;
    }
    private void buildRole() {
        if (modeButton != null)
            modeButton.setText("Mode: " + modeLabel());
        roleControls.removeAllViews();
        String mode = prefs.getString(Forwarding.MODE, "");
        if ("sender".equals(mode)) {
            roleControls.addView(
                action("Destination: " + prefs.getString(Forwarding.PEER_NAME, "Choose device"),
                    this::peers));
            roleControls.addView(action("Pair with selected receiver", this::pair));
            roleControls.addView(
                action("Complete pairing after receiver approval", () -> background(() -> {
                    runtime.setup();
                    Forwarding.Reply result = forwarding.pollPair(runtime);
                    activity.runOnUiThread(() -> message(describe(result)));
                    return null;
                })));
            roleControls.addView(action("Choose source apps ("
                    + prefs.getStringSet(Forwarding.PACKAGES, Collections.emptySet()).size() + ")",
                this::apps));
            roleControls.addView(
                action("Default forwarding schedule and filters", () -> schedule(null)));
            roleControls.addView(action("Per-app schedules and filters", this::appRules));
            roleControls.addView(action("Existing Do not forward exclusion", this::exclusion));
            roleControls.addView(action("Grant notification access",
                ()
                    -> activity.startActivity(
                        new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
            roleControls.addView(
                label("Only notifications Android exposes from selected apps are forwarded. "
                      + "Current notifications become a baseline during setup.",
                    13));
        } else if ("receiver".equals(mode)) {
            roleControls.addView(label(
                "This Vox node: " + prefs.getString(Forwarding.NODE_NAME, defaultName()), 14));
            roleControls.addView(action("Create one-time pairing invitation", this::offer));
            roleControls.addView(action("Authorize waiting Sender", this::approve));
            roleControls.addView(action("Notification permission and channels",
                ()
                    -> activity.startActivity(
                        new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()))));
            roleControls.addView(label("Receiver mode displays forwarded items and never forwards "
                                       + "this phone's notifications.",
                13));
        } else
            roleControls.addView(label(
                "Select a role to finish setup. File sending and receiving are independent.", 14));
        roleControls.addView(action("Unpair notifications",
            ()
                -> new AlertDialog.Builder(activity)
                       .setTitle("Remove notification pairing?")
                       .setMessage("Unsent notification events will be canceled. Taildrop stays "
                                   + "independent.")
                       .setPositiveButton("Unpair", (d, w) -> background(() -> {
                           forwarding.revokePair();
                           runtime.reconcile();
                           activity.runOnUiThread(this::refresh);
                           return null;
                       }))
                       .setNegativeButton("Cancel", null)
                       .show()));
    }
    private void chooseMode() {
        new AlertDialog.Builder(activity)
            .setTitle("Notification mode")
            .setItems(new String[] {"Sender", "Receiver"},
                (d, w) -> {
                    String next = w == 0 ? "sender" : "receiver";
                    if (next.equals(prefs.getString(Forwarding.MODE, "")))
                        return;
                    background(() -> {
                        forwarding.cancelAll("mode_changed");
                        prefs.edit().putString(Forwarding.MODE, next).apply();
                        forwarding.onSettingsChanged("mode_changed");
                        runtime.reconcile();
                        activity.runOnUiThread(() -> {
                            buildRole();
                            refresh();
                        });
                        return null;
                    });
                })
            .show();
    }
    private void changed(String reason) {
        background(() -> {
            forwarding.onSettingsChanged(reason);
            runtime.reconcile();
            if (prefs.getBoolean(Forwarding.ENABLED, false))
                new AutomationEngine().ensureRuntime(activity, "notification settings");
            activity.runOnUiThread(this::refresh);
            return null;
        });
    }
    private void login() {
        runtime.setup();
        background(() -> {
            runtime.command("{\"op\":\"login\"}");
            activity.runOnUiThread(
                ()
                    -> new AlertDialog.Builder(activity)
                           .setTitle("Tailscale sign-in")
                           .setMessage(runtime.status()
                               + ("\n\nOpen the sign-in page once it is available. Completing the "
                                  + "browser page authorizes this Vox node."))
                           .setPositiveButton("Open sign-in page", (d, w) -> openAuth())
                           .setNeutralButton("Refresh status", (d, w) -> login())
                           .setNegativeButton("Close", null)
                           .show());
            return null;
        });
    }
    private void openAuth() {
        String url = runtime.authUrl();
        if (url.isEmpty()) {
            message(runtime.ready() ? "Already connected."
                                    : "Sign-in page is not ready. Refresh status in a moment.");
            return;
        }
        android.net.Uri uri = android.net.Uri.parse(url);
        if (!"https".equals(uri.getScheme())) {
            message("Invalid sign-in URL.");
            return;
        }
        activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
    }
    private void rename() {
        EditText name = input(prefs.getString(Forwarding.NODE_NAME, defaultName()));
        new AlertDialog.Builder(activity)
            .setTitle("Recognizable Vox node name")
            .setView(name)
            .setPositiveButton("Save",
                (d, w) -> {
                    String value = name.getText().toString().trim().toLowerCase(Locale.ROOT);
                    if (!value.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) {
                        message("Use letters, numbers and hyphens, up to 63 characters.");
                        return;
                    }
                    prefs.edit().putString(Forwarding.NODE_NAME, value).apply();
                    background(() -> {
                        runtime.command(
                            new JSONObject().put("op", "rename").put("name", value).toString());
                        return null;
                    });
                    buildRole();
                })
            .setNegativeButton("Cancel", null)
            .show();
    }
    static String defaultName() {
        String s = ("vox-" + Build.MODEL)
                       .toLowerCase(Locale.ROOT)
                       .replaceAll("[^a-z0-9]+", "-")
                       .replaceAll("-+$", "");
        return s.substring(0, Math.min(s.length(), 63));
    }
    private void peers() {
        runtime.setup();
        background(() -> {
            JSONObject result = new JSONObject(runtime.command("{\"op\":\"peers\"}"));
            JSONArray list = result.optJSONArray("peers");
            if (list == null)
                list = new JSONArray();
            ArrayList<JSONObject> choices = new ArrayList<>();
            ArrayList<String> labels = new ArrayList<>();
            String self = runtime.nodeStatus().optString("nodeId");
            for (int i = 0; i < list.length(); i++) {
                JSONObject p = list.optJSONObject(i);
                if (p == null)
                    continue;
                String id = p.optString("id", p.optString("nodeId"));
                if (id.isEmpty() || id.equals(self))
                    continue;
                String compatibility = "Not verified";
                if (choices.size() < 8 && p.optBoolean("online")) {
                    Forwarding.Reply probe =
                        runtime.request(id, "/vox/v1/capabilities", "", "{}", 2500);
                    if (probe.status == 200) {
                        JSONObject cap = new JSONObject(probe.body);
                        if (cap.optInt("version") == 1 || cap.optInt("protocolVersion") == 1)
                            compatibility = "Vox receiver";
                    } else if (probe.status == 404)
                        compatibility = "Other device";
                    else
                        compatibility = "Unavailable / unknown";
                }
                p.put("compatibility", compatibility);
                choices.add(p);
            }
            String selected = prefs.getString(Forwarding.PEER, "");
            if (!selected.isEmpty()) {
                boolean found = false;
                for (JSONObject p : choices)
                    if (selected.equals(p.optString("id", p.optString("nodeId"))))
                        found = true;
                if (!found)
                    choices.add(new JSONObject()
                                    .put("id", selected)
                                    .put("name", prefs.getString(Forwarding.PEER_NAME, selected))
                                    .put("compatibility", "Saved receiver · unavailable"));
            }
            Collections.sort(choices,
                (a, b)
                    -> Boolean.compare(!a.optString("compatibility").equals("Vox receiver"),
                        !b.optString("compatibility").equals("Vox receiver")));
            for (JSONObject p : choices)
                labels.add(p.optString("name", p.optString("hostName", p.optString("id"))) + "\n"
                    + p.optString("compatibility") + " · "
                    + (p.optBoolean("online") ? "online" : "offline / unknown")
                    + (p.has("lastSeen") ? "\nLast seen: " + p.optString("lastSeen") : ""));
            activity.runOnUiThread(() -> {
                if (choices.isEmpty()) {
                    message("No visible peers. Sign in and refresh; no destination was changed.");
                    runtime.endSetup();
                    return;
                }
                new AlertDialog.Builder(activity)
                    .setTitle("Notification destination")
                    .setItems(labels.toArray(new String[0]),
                        (d, w) -> {
                            JSONObject p = choices.get(w);
                            background(() -> {
                                forwarding.selectPeer(p.optString("id", p.optString("nodeId")),
                                    p.optString("name", p.optString("hostName")));
                                runtime.endSetup();
                                activity.runOnUiThread(() -> {
                                    buildRole();
                                    refresh();
                                });
                                return null;
                            });
                        })
                    .setNeutralButton("Refresh", (d, w) -> peers())
                    .setNegativeButton("Cancel", (d, w) -> runtime.endSetup())
                    .setOnCancelListener(d -> runtime.endSetup())
                    .show();
            });
            return null;
        });
    }
    private void pair() {
        if (prefs.getString(Forwarding.PEER, "").isEmpty()) {
            message("Choose the Vox receiver first.");
            return;
        }
        EditText secret = input("");
        secret.setHint("Paste receiver invitation");
        new AlertDialog.Builder(activity)
            .setTitle("Pair selected receiver")
            .setView(secret)
            .setPositiveButton("Request authorization", (d, w) -> background(() -> {
                runtime.setup();
                Forwarding.Reply reply = forwarding.pair(prefs.getString(Forwarding.PEER, ""),
                    secret.getText().toString().trim(), runtime);
                activity.runOnUiThread(() -> message(describe(reply)));
                return null;
            }))
            .setNegativeButton("Cancel", null)
            .show();
    }
    private void offer() {
        runtime.setup();
        background(() -> {
            JSONObject offer = forwarding.createPairingOffer();
            String credential = offer.getString("credential");
            activity.runOnUiThread(
                ()
                    -> new AlertDialog.Builder(activity)
                           .setTitle("One-time receiver invitation")
                           .setMessage(
                               "On the Sender, choose this Vox node and paste this invitation. It "
                               + "expires in ten minutes. Then authorize the Sender here.\n\n"
                               + credential)
                           .setPositiveButton("Copy invitation",
                               (d, w) -> {
                                   android.content.ClipData clip =
                                       android.content.ClipData.newPlainText(
                                           "Vox pairing invitation", credential);
                                   if (Build.VERSION.SDK_INT >= 33) {
                                       android.os.PersistableBundle extras =
                                           new android.os.PersistableBundle();
                                       extras.putBoolean(
                                           android.content.ClipDescription.EXTRA_IS_SENSITIVE,
                                           true);
                                       clip.getDescription().setExtras(extras);
                                   }
                                   ((android.content.ClipboardManager) activity.getSystemService(
                                        Context.CLIPBOARD_SERVICE))
                                       .setPrimaryClip(clip);
                               })
                           .setNegativeButton("Close", null)
                           .show());
            return null;
        });
    }
    private void approve() {
        background(() -> {
            JSONObject pending = forwarding.pendingPair();
            activity.runOnUiThread(() -> {
                if (pending == null) {
                    message(
                        "No Sender is waiting. Request pairing on the Sender, then refresh here.");
                    return;
                }
                new AlertDialog.Builder(activity)
                    .setTitle("Authorize Sender?")
                    .setMessage("Verified tailnet node:\n"
                        + pending.optString("peerID", pending.optString("peerId"))
                        + "\n\nOnly authorize your intended Sender.")
                    .setPositiveButton("Authorize", (d, w) -> background(() -> {
                        forwarding.approvePair();
                        activity.runOnUiThread(
                            () -> message("Authorized. Complete pairing on the Sender."));
                        return null;
                    }))
                    .setNegativeButton("Cancel", null)
                    .show();
            });
            return null;
        });
    }
    private void apps() {
        Set<String> selected =
            new HashSet<>(prefs.getStringSet(Forwarding.PACKAGES, Collections.emptySet()));
        TreeMap<String, String> candidates = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ResolveInfo info : activity.getPackageManager().queryIntentActivities(
                 new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            if (info.activityInfo != null
                && !activity.getPackageName().equals(info.activityInfo.packageName))
                candidates.put(info.activityInfo.packageName,
                    String.valueOf(info.loadLabel(activity.getPackageManager())));
        }
        for (String p : selected)
            if (!candidates.containsKey(p))
                candidates.put(p, p);
        ArrayList<String> packages = new ArrayList<>(candidates.keySet());
        Collections.sort(
            packages, (a, b) -> candidates.get(a).compareToIgnoreCase(candidates.get(b)));
        String[] labels = new String[packages.size()];
        boolean[] checked = new boolean[packages.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = candidates.get(packages.get(i)) + "\n" + packages.get(i);
            checked[i] = selected.contains(packages.get(i));
        }
        new AlertDialog.Builder(activity)
            .setTitle("Forward notifications from")
            .setMultiChoiceItems(labels, checked, (d, w, value) -> checked[w] = value)
            .setPositiveButton("Save",
                (d, w) -> {
                    Set<String> saved = new HashSet<>();
                    for (int i = 0; i < checked.length; i++)
                        if (checked[i])
                            saved.add(packages.get(i));
                    prefs.edit().putStringSet(Forwarding.PACKAGES, saved).apply();
                    changed("apps_changed");
                    buildRole();
                })
            .setNegativeButton("Cancel", null)
            .show();
    }
    private void appRules() {
        ArrayList<String> packages =
            new ArrayList<>(prefs.getStringSet(Forwarding.PACKAGES, Collections.emptySet()));
        Collections.sort(packages);
        if (packages.isEmpty()) {
            message("Choose source apps first.");
            return;
        }
        new AlertDialog.Builder(activity)
            .setTitle("App rule")
            .setItems(packages.toArray(new String[0]), (d, w) -> schedule(packages.get(w)))
            .show();
    }
    private void schedule(String packageName) {
        final JSONObject rule;
        try {
            rule = packageName == null ? new JSONObject() : forwarding.ruleFor(packageName);
        } catch (Exception unavailable) {
            message("Saved rule is unavailable. Unlock and reopen Vox.");
            return;
        }
        LinearLayout fields = column();
        fields.setPadding(24, 8, 24, 8);
        Switch enabled = toggle("Rule enabled",
            packageName == null ? prefs.getBoolean(Forwarding.RULE_ENABLED, false)
                                : rule.optBoolean("enabled", true));
        fields.addView(enabled);
        EditText start = input(minute(packageName == null ? prefs.getInt(Forwarding.ALLOW_START, -1)
                                                          : rule.optInt("start", 0)));
        EditText end = input(minute(
            packageName == null ? prefs.getInt(Forwarding.ALLOW_END, -1) : rule.optInt("end", 0)));
        fields.addView(
            label("Allowed hours in this phone's timezone (HH:MM; equal times = all day)", 13));
        fields.addView(start);
        fields.addView(end);
        fields.addView(label("Weekdays on which the interval starts", 13));
        Set<String> savedDays = prefs.getStringSet(Forwarding.DAYS, Collections.emptySet());
        if (packageName != null && rule.optJSONArray("days") != null) {
            savedDays = new HashSet<>();
            JSONArray days = rule.optJSONArray("days");
            for (int i = 0; i < days.length(); i++) savedDays.add(days.optString(i));
        }
        CheckBox[] days = new CheckBox[7];
        String[] names = {
            "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
        for (int i = 0; i < 7; i++) {
            days[i] = new CheckBox(activity);
            days[i].setText(names[i]);
            days[i].setTextColor(Color.WHITE);
            days[i].setChecked(savedDays.contains(String.valueOf(i + 1)));
            fields.addView(days[i]);
        }
        EditText include = input(packageName == null ? prefs.getString("vox_forward_include", "")
                                                     : rule.optString("include"));
        include.setHint("Include text (optional)");
        fields.addView(include);
        EditText exclude = input(packageName == null ? prefs.getString("vox_forward_exclude", "")
                                                     : rule.optString("exclude"));
        exclude.setHint("Exclude text (optional)");
        fields.addView(exclude);
        Switch finish = toggle("Allow queued events to finish outside allowed hours",
            packageName == null ? prefs.getBoolean(Forwarding.FINISH_OUTSIDE, false)
                                : rule.optBoolean("finishOutside", false));
        fields.addView(finish);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(fields);
        AlertDialog dialog =
            new AlertDialog.Builder(activity)
                .setTitle(packageName == null ? "Default forwarding rule" : packageName)
                .setView(scroll)
                .setPositiveButton("Save", null)
                .setNeutralButton(packageName == null ? "All day, every day" : "Use default",
                    (d, w) -> {
                        if (packageName == null) {
                            prefs.edit()
                                .putInt(Forwarding.ALLOW_START, 0)
                                .putInt(Forwarding.ALLOW_END, 0)
                                .putStringSet(Forwarding.DAYS,
                                    new HashSet<>(Arrays.asList("1", "2", "3", "4", "5", "6", "7")))
                                .putBoolean(Forwarding.RULE_ENABLED, true)
                                .apply();
                            changed("rule_changed");
                        } else
                            background(() -> {
                                forwarding.saveRule(packageName, null);
                                runtime.reconcile();
                                return null;
                            });
                    })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.setOnShowListener(
            d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    int first = parseMinute(start.getText().toString()),
                        last = parseMinute(end.getText().toString());
                    Set<String> selected = new HashSet<>();
                    for (int i = 0; i < 7; i++)
                        if (days[i].isChecked())
                            selected.add(String.valueOf(i + 1));
                    if (selected.isEmpty())
                        throw new IllegalArgumentException("Select at least one weekday.");
                    if (packageName == null) {
                        prefs.edit()
                            .putInt(Forwarding.ALLOW_START, first)
                            .putInt(Forwarding.ALLOW_END, last)
                            .putStringSet(Forwarding.DAYS, selected)
                            .putBoolean(Forwarding.RULE_ENABLED, enabled.isChecked())
                            .putString("vox_forward_include", include.getText().toString())
                            .putString("vox_forward_exclude", exclude.getText().toString())
                            .putBoolean(Forwarding.FINISH_OUTSIDE, finish.isChecked())
                            .apply();
                        changed("rule_changed");
                    } else {
                        JSONObject updated = new JSONObject()
                                                 .put("enabled", enabled.isChecked())
                                                 .put("start", first)
                                                 .put("end", last)
                                                 .put("days", new JSONArray(selected))
                                                 .put("include", include.getText().toString())
                                                 .put("exclude", exclude.getText().toString())
                                                 .put("finishOutside", finish.isChecked());
                        background(() -> {
                            forwarding.saveRule(packageName, updated);
                            runtime.reconcile();
                            return null;
                        });
                    }
                    dialog.dismiss();
                } catch (Exception e) {
                    message(
                        e instanceof IllegalArgumentException ? e.getMessage() : "Invalid rule.");
                }
            }));
        dialog.show();
    }
    private void exclusion() {
        LinearLayout fields = column();
        Switch enabled = toggle("Do not forward during this exclusion",
            prefs.getBoolean(AutomationPrefs.WORK_FORWARD_RULE_ENABLED, false));
        fields.addView(enabled);
        EditText start = input(
                     minute(prefs.getInt(AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE, 480))),
                 end = input(
                     minute(prefs.getInt(AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE, 1020)));
        fields.addView(start);
        fields.addView(end);
        Spinner days = new Spinner(activity);
        days.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
            new String[] {"Every day", "Weekdays", "Weekends"}));
        String day = prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE, "weekdays");
        days.setSelection("every".equals(day) ? 0 : "weekends".equals(day) ? 2 : 1);
        fields.addView(days);
        Switch workOnly = toggle("Only at saved Work places",
            !"anywhere".equals(
                prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE, "work")));
        fields.addView(workOnly);
        new AlertDialog.Builder(activity)
            .setTitle("Existing exclusion filter")
            .setView(fields)
            .setPositiveButton("Save",
                (d, w) -> {
                    try {
                        prefs.edit()
                            .putBoolean(
                                AutomationPrefs.WORK_FORWARD_RULE_ENABLED, enabled.isChecked())
                            .putInt(AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE,
                                parseMinute(start.getText().toString()))
                            .putInt(AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE,
                                parseMinute(end.getText().toString()))
                            .putString(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE,
                                new String[] {"every", "weekdays",
                                    "weekends"}[days.getSelectedItemPosition()])
                            .putString(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE,
                                workOnly.isChecked() ? "work" : "anywhere")
                            .apply();
                        changed("rule_changed");
                    } catch (IllegalArgumentException e) {
                        message(e.getMessage());
                    }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }
    private void history() {
        background(() -> {
            List<JSONObject> records = forwarding.history();
            Collections.sort(
                records, (a, b) -> Long.compare(b.optLong("observedMs"), a.optLong("observedMs")));
            StringBuilder text = new StringBuilder();
            for (JSONObject row : records) text.append(recordText(row)).append("\n\n");
            activity.runOnUiThread(
                ()
                    -> new AlertDialog.Builder(activity)
                           .setTitle("Notification history")
                           .setMessage(
                               text.length() == 0 ? "No notification records." : text.toString())
                           .setPositiveButton(
                               "Retry eligible failures", (d, w) -> background(() -> {
                                   forwarding.retryEligible();
                                   runtime.wake();
                                   return null;
                               }))
                           .setNeutralButton("Cancel pending", (d, w) -> background(() -> {
                               forwarding.cancelAll("user_canceled");
                               return null;
                           }))
                           .setNegativeButton("Close", null)
                           .show());
            return null;
        });
    }
    void openRecord(String id) {
        background(() -> {
            JSONObject record = forwarding.record(id);
            if (record != null) {
                activity.runOnUiThread(() -> message(recordText(record)));
                return null;
            }
            activity.runOnUiThread(
                () -> message("This notification record is no longer retained."));
            return null;
        });
    }
    private String recordText(JSONObject row) {
        if ("legacy_sms".equals(row.optString("kind")))
            return "Legacy SMS forwarding · retired\n" + row.optString("error");
        String when =
            java.text.DateFormat.getDateTimeInstance().format(new Date(row.optLong("observedMs")));
        return row.optString("sourceName") + " · " + row.optString("appLabel") + "\n" + when + "\n"
            + row.optString("state").replace('_', ' ') + "\n" + row.optString("title") + "\n"
            + row.optString("text")
            + (row.optString("error").isEmpty() ? ""
                                                : "\n" + row.optString("error").replace('_', ' '));
    }
    private void test() {
        runtime.setup();
        background(() -> {
            Forwarding.Reply r = forwarding.test(runtime);
            activity.runOnUiThread(() -> message(describe(r)));
            return null;
        });
    }
    private void diagnostics() {
        JSONObject n = runtime.nodeStatus();
        String details = "Vox 0.3.0 · protocol 1\n" + runtime.status()
            + "\nTailscale " + n.optString("version", "1.104.2") + " · Go 1.27.3"
            + "\nNode: " + n.optString("nodeId", "unknown")
            + "\nPending: " + forwarding.pendingCount() + "\n" + forwarding.status();
        new AlertDialog.Builder(activity)
            .setTitle("Connection diagnostics")
            .setMessage(details)
            .setPositiveButton("Close", null)
            .show();
    }
    private String describe(Forwarding.Reply r) {
        try {
            JSONObject b = new JSONObject(r.body);
            return b.optString("message",
                b.optString("error",
                    r.status >= 200 && r.status < 300
                        ? "Request saved. Follow the pairing status on both phones."
                        : "Request unavailable (" + r.status + ")."));
        } catch (Exception e) {
            return "Request status: " + r.status;
        }
    }
    private void background(Callable<?> task) {
        work.execute(() -> {
            try {
                task.call();
            } catch (Exception e) {
                activity.runOnUiThread(
                    ()
                        -> message("Action could not finish (" + e.getClass().getSimpleName()
                            + "). Check setup and connection."));
            }
        });
    }
    private void message(String text) {
        new AlertDialog.Builder(activity).setMessage(text).setPositiveButton("OK", null).show();
    }
    private LinearLayout column() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    private TextView label(String text, int size) {
        TextView v = new TextView(activity);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(Color.WHITE);
        v.setPadding(0, 10, 0, 8);
        return v;
    }
    private Button action(String text, Runnable click) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> click.run());
        return b;
    }
    private Switch toggle(String label, boolean checked) {
        Switch s = new Switch(activity);
        s.setText(label);
        s.setTextColor(Color.WHITE);
        s.setChecked(checked);
        s.setPadding(0, 12, 0, 12);
        return s;
    }
    private EditText input(String value) {
        EditText t = new EditText(activity);
        t.setText(value);
        t.setTextColor(Color.WHITE);
        t.setHintTextColor(Color.LTGRAY);
        t.setSingleLine(true);
        return t;
    }
    private static String minute(int value) {
        return value < 0 ? "" : String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60);
    }
    private static int parseMinute(String value) {
        if (!value.matches("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]"))
            throw new IllegalArgumentException("Enter a time as HH:MM.");
        String[] v = value.split(":");
        return Integer.parseInt(v[0]) * 60 + Integer.parseInt(v[1]);
    }
}
