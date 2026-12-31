package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PhonePlusActivity extends Activity {
    private static final int IMPORT = 801, EXPORT = 802;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private LinearLayout page;
    private TextView status, timing, details, outcome, archive;
    private Button check, repair, save, pick;
    private Switch monitor, automatic;
    private boolean forceStopped;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> render();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!PhonePlusMonitor.unlocked(this)) {
            TextView locked = new TextView(this);
            locked.setText(R.string.phoneplus_locked);
            setContentView(locked);
            return;
        }
        prefs = PhonePlusMonitor.prefs(this);
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                for (ApplicationStartInfo info : getSystemService(ActivityManager.class).getHistoricalProcessStartReasons(1))
                    if (info.getPid() == android.os.Process.myPid()) forceStopped = info.wasForceStopped();
            } catch (RuntimeException ignored) { /* No inference from missing process history. */ }
        }
        ScrollView scroll = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(30));
        scroll.addView(page);
        setContentView(scroll);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        button(page, "Back", this::finish);
        text(page, "Phone+ health and recovery", 24, true);
        text(page, "Checks the dialer and Transcriber on this phone. Keeps +PLUS AI separate.", 15, false);
        LinearLayout panel = card();
        status = text(panel, "", 19, true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        timing = text(panel, "", 14, false);
        outcome = text(panel, "", 15, true);
        check = button(panel, "Check now", () -> PhonePlusMonitor.manual(this));
        repair = button(panel, "Restore missing call permissions", () -> confirm(false));
        text(panel, "Checks may ask for root. A successful check cannot confirm live call audio or screening.", 14, false);

        panel = card();
        monitor = toggle(panel, "Monitor after boot and on resume");
        automatic = toggle(panel, "Restore missing call permissions automatically");
        monitor.setOnClickListener(v -> {
            PhonePlusMonitor.enabled(this, monitor.isChecked());
            render();
        });
        automatic.setOnClickListener(v -> {
            if (automatic.isChecked()) {
                automatic.setChecked(false);
                confirm(true);
            } else prefs.edit().putBoolean("auto", false).apply();
        });
        text(panel, "Runs after first unlock. Android can delay delivery. A force-stop prevents checks until you reopen Vox.", 14, false);
        button(panel, "Notification settings", () -> launch(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));

        panel = card();
        text(panel, "Findings", 19, true);
        details = text(panel, "", 15, false);
        details.setTextIsSelectable(true);
        button(panel, "Open Phone+", this::openPhone);
        button(panel, "Android default apps", () -> launch(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)));
        button(panel, "Phone+ app info", () -> info(PhonePlusHealth.PHONE));
        button(panel, "Transcriber app info", () -> info(PhonePlusHealth.TRANSCRIBER));

        panel = card();
        text(panel, "Original module installer", 19, true);
        archive = text(panel, "Checking Flash-a-holic’s original ZIP cache…", 15, false);
        text(panel, PhonePlusInstaller.NAME + "\nAndroid 17 · arm64 · KernelSU Next · owner only", 14, false);
        pick = button(panel, "Keep verified original ZIP", () -> choose(IMPORT));
        save = button(panel, "Export original ZIP", () -> choose(EXPORT));
        save.setEnabled(false);
        text(panel, "Save a copy off the phone. In Flash-a-holic you can also export the original from a verified backup. A recovery tar cannot be flashed.", 14, false);
        button(panel, "Open Flash-a-holic", () -> launch(new Intent(this, FlashActivity.class)));
        text(panel, "For an in-place repair, back up calls first. Check the current mount provider and matching versions. Keep a fallback dialer. Only on a compatible setup, install the original in the manager, reboot once, unlock and check again. Never replace a different signer or version.", 15, false);
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        if (prefs != null) prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    @Override protected void onResume() {
        super.onResume();
        if (prefs == null) return;
        PhonePlusMonitor.resume(this);
        render();
        files(0, null);
    }

    @Override protected void onStop() {
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(listener);
        super.onStop();
    }

    private void confirm(boolean auto) {
        new AlertDialog.Builder(this).setTitle(auto ? "Allow automatic repair?" : "Restore missing grants once?")
                .setMessage("Use the verified 0.2.0 module Action for Phone+ only, at most once per boot. "
                        + "It can grant CAPTURE_AUDIO_OUTPUT, MODIFY_AUDIO_ROUTING and MODIFY_PHONE_STATE. "
                        + "This allows call audio access and changes to audio routing and phone state. "
                        + "Both default roles must already be Phone+. Microphone access stays under Android control.")
                .setPositiveButton(auto ? "Allow automatic repair" : "Restore once", (d, w) -> {
                    if (auto && monitor.isChecked()) prefs.edit().putBoolean("auto", true).apply();
                    PhonePlusMonitor.manual(this, !auto);
                }).setNegativeButton("Cancel", null).show();
    }

    private void render() {
        boolean enabled = prefs.getBoolean("enabled", false);
        boolean busy = PhonePlusMonitor.running() && prefs.contains("pending");
        int boot = PhonePlusMonitor.boot(this);
        boolean current = boot >= 0 && prefs.getInt("lastBoot", -2) == boot;
        monitor.setChecked(enabled);
        automatic.setEnabled(enabled && !busy);
        automatic.setChecked(enabled && prefs.getBoolean("auto", false));
        check.setEnabled(!busy);
        repair.setVisibility(!busy && current && prefs.getBoolean("canRepair", false)
                && prefs.getInt("attempt", -1) != boot ? View.VISIBLE : View.GONE);
        status.setText(busy ? prefs.getString("pending", "") : prefs.contains("pending")
                ? "Check interrupted. Check again." : !current && prefs.contains("status")
                ? "Previous result · check again" : prefs.getString("status", "Not checked"));
        StringBuilder t = new StringBuilder();
        if (prefs.contains("status")) t.append(DateFormat.getDateTimeInstance().format(new Date(prefs.getLong("time", 0))));
        if (enabled) {
            if (boot < 0) t.append("\nBoot ID unavailable. Repair blocked.");
            else if (prefs.getInt("received", -2) != boot) t.append("\nNo boot/unlock event recorded this boot. Resume checks are available.");
            if (forceStopped) t.append("\nAndroid reported a force-stop before this launch.");
            if (prefs.contains("scheduled")) t.append("\n").append(prefs.getString("scheduled", ""));
            String blocked = PhonePlusMonitor.blocked(this);
            if (!blocked.isEmpty()) t.append("\n").append(blocked).append(" Check results here.");
        } else t.append("\nMonitoring off · manual checks only");
        timing.setText(t.toString().trim());
        outcome.setText(prefs.getBoolean("uncertain", false) ? "Previous repair unconfirmed. Review before retrying."
                : current && !busy ? prefs.getString("outcome", "") : "");
        outcome.setVisibility(outcome.length() > 0 ? View.VISIBLE : View.GONE);
        details.setText(prefs.contains("status") ? prefs.getString("report", "")
                : "Run a check to review system apps, roles, call grants and mounts.");
    }

    private void openPhone() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(PhonePlusHealth.PHONE);
        if (intent == null || prefs.getInt("lastBoot", -2) != PhonePlusMonitor.boot(this)
                || !prefs.getBoolean("phoneVerified", false)) {
            info(PhonePlusHealth.PHONE);
            return;
        }
        launch(intent);
    }

    private void info(String pkg) {
        launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
    }

    private void launch(Intent intent) {
        try { startActivity(intent); }
        catch (RuntimeException unavailable) { message("This app or setting is unavailable. Check Android Settings."); }
    }

    private void choose(int mode) {
        Intent intent = new Intent(mode == IMPORT ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(mode == IMPORT ? "*/*" : "application/zip");
        if (mode == EXPORT) intent.putExtra(Intent.EXTRA_TITLE, PhonePlusInstaller.NAME);
        try { startActivityForResult(intent, mode); }
        catch (RuntimeException unavailable) { message("No document picker available."); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result == RESULT_OK && (request == IMPORT || request == EXPORT) && data != null && data.getData() != null)
            files(request, data.getData());
    }

    private void files(int action, Uri uri) {
        Context app = getApplicationContext();
        pick.setEnabled(false);
        save.setEnabled(false);
        FILES.execute(() -> {
            boolean present = false;
            String notice = null;
            try {
                if (action == IMPORT) PhonePlusInstaller.retain(app, uri);
                if (action == EXPORT) PhonePlusInstaller.export(app, uri);
                present = PhonePlusInstaller.available(app);
                if (action == IMPORT) notice = "Original ZIP verified and saved in Flash-a-holic.";
                if (action == EXPORT) notice = "Export verified by SHA-256.";
            } catch (Exception failure) {
                notice = action == IMPORT ? "Import refused. Check storage and select the unchanged 0.2.0 ZIP. Different builds and recovery snapshots are incompatible."
                        : action == EXPORT ? "Export unverified. Do not flash the output."
                        : "Cache unavailable or damaged. Select the verified original again.";
            }
            boolean verified = present;
            String result = notice;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                pick.setEnabled(true);
                save.setEnabled(verified);
                archive.setText(verified ? "Original 0.2.0 ZIP verified by SHA-256."
                        : "No verified installer available here. Choose the original ZIP.");
                if (result != null) message(result);
            });
        });
    }

    private void message(String value) {
        new AlertDialog.Builder(this).setMessage(value).setPositiveButton("OK", null).show();
    }

    private LinearLayout card() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(getColor(R.color.panel_bg));
        panel.setBackground(bg);
        panel.setPadding(dp(14), dp(12), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        page.addView(panel, lp);
        return panel;
    }

    private TextView text(LinearLayout panel, String label, int size, boolean bold) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextSize(size);
        v.setTextColor(getColor(bold ? R.color.text_primary : R.color.text_secondary));
        v.setPadding(0, dp(4), 0, dp(6));
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        panel.addView(v);
        return v;
    }

    private Switch toggle(LinearLayout panel, String label) {
        Switch v = new Switch(this);
        v.setText(label);
        v.setMinHeight(dp(52));
        v.setSwitchPadding(dp(12));
        v.setTextSize(16);
        panel.addView(v);
        return v;
    }

    private Button button(LinearLayout panel, String label, Runnable action) {
        Button v = new Button(this);
        v.setText(label);
        v.setAllCaps(false);
        v.setMinHeight(dp(48));
        v.setOnClickListener(clicked -> action.run());
        panel.addView(v);
        return v;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
