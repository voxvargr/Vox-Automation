package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.Manifest;
import android.content.pm.PackageManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Switch;

/** Setup, opt-in automatic transcription, manual checks and truthful status. */
final class CallTranscriptPanel {
    private final Activity activity;
    private final CallTranscriptManager manager;
    private final LinearLayout root;
    private final TextView folder;
    private final TextView connection;
    private final TextView status;
    private final TextView modelDiagnostic;
    private final TextView phoneIdentity;
    private final Button check;
    private final Switch automatic;
    private final Switch ignoreShort;
    private final Switch notifyComplete;
    private final Switch notifyFailure;
    private final TextView automaticStatus;
    private boolean refreshing;

    CallTranscriptPanel(Activity activity) {
        this.activity = activity;
        manager = CallTranscriptManager.get(activity);
        root = column();
        root.setPadding(12, 16, 12, 16);
        root.addView(label("Send recordings through the private desktop connection and save verified "
                + "transcripts beside the originals. Automatic mode also checks existing recordings "
                + "that have no transcript.", 13, false));
        automatic = toggle("Auto transcribe after calls", this::changeAutomatic);
        root.addView(automatic);
        root.addView(label("After a phone call ends, wait at least 5 seconds, upload stable recordings, "
                + "then retrieve results automatically. Android may delay background jobs. "
                + "Turning this off stops automatic transfers; desktop work already accepted can finish.", 13, false));
        ignoreShort = option("Ignore recordings shorter than 5 seconds", CallTranscriptOptions.IGNORE_SHORT, false);
        notifyComplete = option("Notify when a transcript is ready", CallTranscriptOptions.NOTIFY_COMPLETE, true);
        notifyFailure = option("Notify on failure or a recording conflict", CallTranscriptOptions.NOTIFY_FAILURE, true);
        root.addView(ignoreShort);
        root.addView(label("The duration filter also applies to manual checks. Unknown duration is withheld "
                + "while this option is on; recordings already uploaded still return normally.", 13, false));
        root.addView(notifyComplete);
        root.addView(notifyFailure);
        automaticStatus = label("", 13, false);
        root.addView(automaticStatus);
        folder = label("", 14, false);
        connection = label("", 14, false);
        phoneIdentity = label("", 13, false);
        status = label("", 13, false);
        modelDiagnostic = label("", 13, false);
        modelDiagnostic.setTextIsSelectable(true);
        root.addView(folder);
        root.addView(action("Choose Recordings/calls folder", this::chooseFolder));
        root.addView(connection);
        root.addView(action("Choose Tailscale desktop", () -> DesktopConnectionPanel.chooseDesktop(activity, this::refresh)));
        check = action("Check recordings", this::startCheck);
        root.addView(check);
        root.addView(status);
        root.addView(modelDiagnostic);
        root.addView(action("Recover interrupted sidecar return", this::confirmRecovery));
        refresh();
    }

    LinearLayout view() { return root; }

    void refresh() {
        refreshing = true;
        automatic.setChecked(CallTranscriptAuto.enabled(activity));
        ignoreShort.setChecked(CallTranscriptOptions.ignoreShort(activity));
        notifyComplete.setChecked(CallTranscriptOptions.prefs(activity)
                .getBoolean(CallTranscriptOptions.NOTIFY_COMPLETE, false));
        notifyFailure.setChecked(CallTranscriptOptions.prefs(activity)
                .getBoolean(CallTranscriptOptions.NOTIFY_FAILURE, false));
        refreshing = false;
        String autoDetail = CallTranscriptAuto.summary(activity);
        NotificationManager notifications = activity.getSystemService(NotificationManager.class);
        if ((notifyComplete.isChecked() || notifyFailure.isChecked()) && !notifications.areNotificationsEnabled()) {
            autoDetail += " Android notifications are blocked; allow them in app settings to receive notices.";
        }
        automaticStatus.setText(autoDetail);
        folder.setText(manager.folderSummary());
        connection.setText(manager.connectionSummary());
        String id = ForwardRuntime.get(activity).nodeStatus().optString("nodeId");
        phoneIdentity.setText(id.isEmpty() ? "Phone node ID: connect/sign in first"
                : "Phone node ID: " + id);
        status.setText(manager.status());
        String report = manager.modelDiagnostic();
        modelDiagnostic.setText(report.isEmpty() ? "" : "Latest LM Studio report:\n" + report
                + " Summary model selection is in the PC worker settings.");
        modelDiagnostic.setVisibility(report.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
        check.setEnabled(!manager.isRunning());
        check.setText(manager.isRunning() ? "Checking recordings..." : "Check recordings");
    }

    void onFolderResult(Intent data) {
        try {
            Uri tree = data == null ? null : data.getData();
            manager.setFolder(activity, tree, data == null ? 0 : data.getFlags());
            Toast.makeText(activity, "Recordings folder saved", Toast.LENGTH_SHORT).show();
        } catch (Exception failure) {
            message(failure.getMessage());
        }
        refresh();
    }

    void onConnectionResult(Intent data) {
        try {
            if (data == null || data.getData() == null) throw new IllegalArgumentException("No connection file selected");
            manager.importConnection(data.getData());
            Toast.makeText(activity, "Desktop connection imported", Toast.LENGTH_SHORT).show();
        } catch (Exception failure) {
            message(failure.getMessage());
        }
        refresh();
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try { activity.startActivityForResult(intent, MainActivity.REQUEST_CALL_FOLDER); }
        catch (RuntimeException failure) { message("No folder picker is available"); }
    }

    private void chooseConnection() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { activity.startActivityForResult(intent, MainActivity.REQUEST_CALL_CONNECTION); }
        catch (RuntimeException failure) { message("No file picker is available"); }
    }

    private void copyPhoneId() {
        String id = ForwardRuntime.get(activity).nodeStatus().optString("nodeId");
        if (id.isEmpty()) {
            message("Open Sign in / connection status first, then retry when connected");
            return;
        }
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText("Vox phone node ID", id));
        Toast.makeText(activity, "Phone node ID copied", Toast.LENGTH_SHORT).show();
    }

    private void startCheck() {
        try {
            CallTranscriptWork.schedule(activity);
            Toast.makeText(activity, "Recording check started", Toast.LENGTH_SHORT).show();
        } catch (Exception failure) {
            message(failure.getMessage());
        }
        refresh();
    }

    private void confirmClearConnection() {
        new AlertDialog.Builder(activity)
                .setTitle("Remove desktop connection?")
                .setMessage("This removes the private worker token from this phone. Recordings and transcripts are untouched.")
                .setPositiveButton("Remove", (dialog, which) -> {
                    manager.clearConnection();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmRecovery() {
        new AlertDialog.Builder(activity)
                .setTitle("Check interrupted sidecar creation?")
                .setMessage("Vox will clear a blocked create marker only when no same-named sidecar exists. "
                        + "It will never adopt or overwrite an ambiguous file.")
                .setPositiveButton("Check", (dialog, which) -> new Thread(() -> {
                    try {
                        String result = manager.recoverInterruptedCreations();
                        activity.runOnUiThread(() -> {
                            message(result);
                            refresh();
                        });
                    } catch (Exception failure) {
                        activity.runOnUiThread(() -> message(failure.getMessage()));
                    }
                }, "vox-call-recovery").start())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void message(String value) {
        Toast.makeText(activity, value == null ? "Call transcript setup failed" : value,
                Toast.LENGTH_LONG).show();
    }

    private void changeAutomatic() {
        if (automatic.isChecked() && activity.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {Manifest.permission.READ_PHONE_STATE}, 7406);
            message("Allow Phone permission, then enable automatic transcription again");
        } else {
            try { CallTranscriptAuto.setEnabled(activity, automatic.isChecked()); }
            catch (Exception failure) { message(failure.getMessage()); }
        }
        refresh();
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    private TextView label(String value, int size, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.rgb(231, 237, 241));
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(8, 8, 8, 8);
        return view;
    }

    private Button action(String value, Runnable action) {
        Button button = new Button(activity);
        button.setText(value);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private Switch toggle(String text, Runnable changed) {
        Switch control = new Switch(activity);
        control.setText(text);
        control.setTextColor(Color.rgb(231, 237, 241));
        control.setPadding(8, 12, 8, 12);
        control.setOnCheckedChangeListener((button, checked) -> {
            if (!refreshing) changed.run();
        });
        return control;
    }

    private Switch option(String text, String key, boolean notificationOption) {
        Switch control = toggle(text, () -> { });
        control.setOnCheckedChangeListener((button, checked) -> {
            if (refreshing) return;
            CallTranscriptOptions.prefs(activity).edit().putBoolean(key, checked).apply();
            if (notificationOption && checked && android.os.Build.VERSION.SDK_INT >= 33
                    && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 7407);
            }
            if (!notificationOption) CallTranscriptAuto.afterManualRun(activity);
            refresh();
        });
        return control;
    }
}
