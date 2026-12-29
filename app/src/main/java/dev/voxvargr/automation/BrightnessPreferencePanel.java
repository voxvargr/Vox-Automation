package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Top-level settings. Only explicit finite operations can change the native curve. */
final class BrightnessPreferencePanel {
    private final Activity activity;
    private final BrightnessPreferenceCoordinator coordinator;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinearLayout root;
    private final LinearLayout screens;
    private final LinearLayout linkedControl;
    private final Switch enabled;
    private final Switch linked;
    private final TextView status;
    private final TextView diagnostics;
    private final List<View> operationControls = new ArrayList<>();
    private final Map<String, Integer> weights = new LinkedHashMap<>();
    private JSONObject state = new JSONObject();
    private int weight;
    private boolean updating;
    private boolean destroyed;
    private boolean busy;

    BrightnessPreferencePanel(Activity activity) {
        this.activity = activity;
        coordinator = new BrightnessPreferenceCoordinator(activity.getApplicationContext());
        root = column();
        root.setPadding(0, dp(12), 0, dp(4));
        enabled = toggle("Enable brightness preference");
        root.addView(enabled);
        root.addView(text("Prefer a dimmer or brighter automatic brightness curve. Android still "
                + "adjusts brightness as lighting changes. The effect depends on your phone.", 13, false));
        linked = toggle("Use the same preference for all internal screens");
        linked.setChecked(true);
        root.addView(linked);
        linkedControl = column();
        root.addView(linkedControl);
        screens = column();
        root.addView(screens);
        status = text("Disabled · Neutral", 14, false);
        status.setPadding(0, dp(8), 0, dp(4));
        root.addView(status);
        root.addView(text("Weights are preferences, not brightness percentages. Tap Apply after "
                + "changing a weight. Neutral and Disable release Vox’s adjustment.", 12, false));
        LinearLayout first = row();
        first.addView(button("Apply", () -> applyDraft()), weighted());
        first.addView(button("Check status", () -> run(() -> coordinator.checkStatus(), false)), weighted());
        root.addView(first);
        root.addView(button("Restore original", () -> run(() -> coordinator.restoreOriginal(), true)));
        root.addView(button("Adopt Android’s current curve as baseline", () ->
                new AlertDialog.Builder(activity)
                        .setTitle("Adopt current brightness curve?")
                        .setMessage("Save Android’s current curve as the new unweighted baseline for each "
                                + "screen. Previous recovery snapshots are retained. This does not apply "
                                + "a preference; use Apply afterward.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Adopt baseline", (dialog, which) ->
                                run(() -> coordinator.adoptCurrentBaseline(), true)).show()));
        root.addView(text("Restore original before uninstalling. Android may keep a custom curve "
                + "after the app is removed. If Android updates the curve, Vox respects it until "
                + "you explicitly adopt it.", 12, false));
        diagnostics = text("", 11, false);
        diagnostics.setTypeface(Typeface.MONOSPACE);
        diagnostics.setTextIsSelectable(true);
        diagnostics.setVisibility(View.GONE);
        Button details = button("Diagnostics ▸", () -> {
            boolean show = diagnostics.getVisibility() != View.VISIBLE;
            diagnostics.setVisibility(show ? View.VISIBLE : View.GONE);
        });
        operationControls.remove(details);
        root.addView(details);
        root.addView(diagnostics);
        enabled.setOnCheckedChangeListener((view, checked) -> {
            if (updating || busy) return;
            if (!checked) applyDraft();
            else status.setText("Ready to apply your preference. Tap Apply.");
        });
        linked.setOnCheckedChangeListener((view, checked) -> {
            if (!updating) renderWeights();
        });
        renderWeights();
        run(() -> {
            JSONObject saved = coordinator.settings();
            JSONArray displays = saved.optJSONArray("displays");
            return saved.optBoolean("enabled") || displays != null && displays.length() > 0
                    ? coordinator.checkStatus() : saved;
        }, true);
    }

    View view() { return root; }

    void onResume() {
        // Existing owned state is checked once on app open; no repeating callback or boot replay.
        if (!busy && (state.optBoolean("enabled") || state.optJSONArray("displays") != null
                && state.optJSONArray("displays").length() > 0)) {
            run(() -> coordinator.checkStatus(), false);
        }
    }

    void destroy() {
        destroyed = true;
        // An already prepared transaction finishes within the transport's finite deadline.
        worker.shutdown();
    }

    private void applyDraft() {
        final boolean selectedEnabled = enabled.isChecked();
        final boolean selectedLinked = linked.isChecked();
        final int selectedWeight = weight;
        final Map<String, Integer> selectedWeights = new LinkedHashMap<>(weights);
        run(() -> coordinator.apply(selectedEnabled, selectedLinked, selectedWeight, selectedWeights), true);
    }

    private void run(Callable<JSONObject> action, boolean reloadDraft) {
        if (busy || destroyed) return;
        busy = true;
        setBusy(true);
        status.setText("Checking brightness configuration…");
        worker.submit(() -> {
            JSONObject result = null;
            String error = null;
            try {
                result = action.call();
            } catch (Exception failure) {
                error = "Brightness operation failed. Check status before trying again.";
                AutomationPrefs.log(activity.getApplicationContext(),
                        "Brightness operation: " + failure.getClass().getSimpleName());
            }
            final JSONObject completed = result;
            final String message = error;
            activity.runOnUiThread(() -> {
                if (destroyed) return;
                busy = false;
                setBusy(false);
                if (completed != null) accept(completed, reloadDraft);
                else status.setText(message);
            });
        });
    }

    private void accept(JSONObject result, boolean reloadDraft) {
        state = result;
        updating = true;
        if (reloadDraft) {
            enabled.setChecked(result.optBoolean("enabled", false));
            linked.setChecked(result.optBoolean("linked", true));
            weight = bounded(result.optInt("weight", 0));
            weights.clear();
            JSONObject saved = result.optJSONObject("perDisplayWeights");
            if (saved != null) {
                java.util.Iterator<String> keys = saved.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    weights.put(key, bounded(saved.optInt(key, 0)));
                }
            }
        }
        updating = false;
        String code = result.optString("status", "");
        String message = result.optString("message", result.optString("lastStatus", ""));
        String summary = readableStatus(code, message);
        if ("ACTIVE_VERIFIED".equals(code) && !result.optBoolean("enabled")) {
            summary = "Vox management is disabled. Original brightness configuration restored.";
        }
        if (message.contains("Native dimming limits")) {
            summary += " Android’s dimming limit restricted this preference.";
        }
        if (result.optBoolean("recoveryPending")) {
            summary += " Recovery is pending; an earlier adjustment may remain. Check status before applying again.";
        } else if (message.contains("Restore is still pending")) {
            summary += " The previous adjustment may remain until Restore original succeeds.";
        }
        status.setText(summary);
        try {
            String report = result.toString(2);
            diagnostics.setText(report.length() > 24000 ? report.substring(0, 24000) + "\n…" : report);
        } catch (Exception ignored) {
            diagnostics.setText("Diagnostic formatting failed.");
        }
        renderWeights();
    }

    private String readableStatus(String code, String detail) {
        switch (code) {
            case "CHANGED_EXTERNALLY": return "Android updated the brightness curve. Adopt the current curve before applying again.";
            case "INACTIVE_PENDING": return "Configuration stored; live verification pending for an inactive screen.";
            case "ACTIVE_VERIFIED": return "Brightness preference verified by Android’s active brightness engine.";
            case "ROOT_DENIED": return "Root access unavailable. Grant Vox root access, then check status.";
            case "TIMEOUT": return "Brightness check timed out. Check status before applying again.";
            case "UNSUPPORTED": return "This phone’s brightness configuration cannot be safely changed or restored. See diagnostics.";
            case "REJECTED": return "The brightness change was rejected. Check diagnostics before trying again.";
            case "ERROR": return "The brightness operation could not finish. Check status and diagnostics before trying again.";
            default:
                String lower = detail.toLowerCase(Locale.ROOT);
                if (lower.contains("binder") || lower.contains("mapper") || lower.contains("nits") || lower.contains("gamma"))
                    return "Brightness configuration checked. See diagnostics for compatibility details.";
                return detail.isEmpty() ? (enabled.isChecked() ? "Ready to apply" : "Disabled · Neutral") : detail;
        }
    }

    private void renderWeights() {
        linkedControl.removeAllViews();
        screens.removeAllViews();
        linkedControl.setVisibility(linked.isChecked() ? View.VISIBLE : View.GONE);
        if (linked.isChecked()) addWeight(linkedControl, "Preference", null, weight);
        JSONArray displays = state.optJSONArray("displays");
        if (displays == null || displays.length() == 0) {
            if (!linked.isChecked()) screens.addView(text("Check status to discover internal screens.", 13, false));
            return;
        }
        for (int i = 0; i < displays.length(); i++) {
            JSONObject display = displays.optJSONObject(i);
            if (display == null) continue;
            String id = display.optString("displayId");
            String name = display.optString("name", "Internal screen " + (i + 1));
            if (!weights.containsKey(id)) weights.put(id, weight);
            if (!linked.isChecked()) addWeight(screens, name, id, weights.get(id));
            String screenStatus = display.optString("status", "");
            String summary = name + (display.optBoolean("active") ? " · Active" : " · Inactive");
            if (!display.optBoolean("writeSupported")) summary += " · Changes unavailable";
            if ("INACTIVE_PENDING".equals(screenStatus)) summary += " · Live verification pending";
            if (display.optInt("limitedNodes", 0) > 0) summary += " · Native dimming limit reached";
            screens.addView(text(summary, 12, false));
        }
        setBusy(busy);
    }

    private void addWeight(LinearLayout parent, String title, String id, int initial) {
        TextView value = text(title + ": " + weightLabel(initial), 14, false);
        parent.addView(value);
        SeekBar slider = new SeekBar(activity);
        slider.setMax(200);
        slider.setProgress(initial + 100);
        slider.setContentDescription(title + ": Dimmer to Brighter, preference weight");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int selected = progress - 100;
                if (id == null) weight = selected; else weights.put(id, selected);
                value.setText(title + ": " + weightLabel(selected));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        parent.addView(slider, full());
        LinearLayout presets = row();
        for (int preset : new int[]{-20, -10, 0, 10, 20}) {
            Button button = button(preset > 0 ? "+" + preset : String.valueOf(preset), () -> slider.setProgress(preset + 100));
            operationControls.remove(button); // These controls belong to the rebuilt weight view.
            button.setTextSize(11);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            presets.addView(button, weighted());
        }
        parent.addView(presets);
    }

    private static String weightLabel(int value) {
        return value == 0 ? "Neutral (0)" : String.format(Locale.US, "%s (%+d)", value < 0 ? "Dimmer" : "Brighter", value);
    }

    private static int bounded(int value) { return Math.max(-100, Math.min(100, value)); }

    private void setBusy(boolean value) {
        enabled.setEnabled(!value);
        linked.setEnabled(!value);
        for (View control : operationControls) control.setEnabled(!value);
        enableChildren(linkedControl, !value);
        enableChildren(screens, !value);
    }

    private void enableChildren(View view, boolean value) {
        view.setEnabled(value);
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
            enableChildren(((ViewGroup) view).getChildAt(i), value);
    }

    private Switch toggle(String label) {
        Switch view = new Switch(activity);
        view.setText(label);
        view.setTextSize(14);
        view.setTextColor(Color.parseColor("#F4F7F8"));
        view.setPadding(0, dp(6), 0, dp(6));
        return view;
    }

    private Button button(String label, Runnable action) {
        Button view = new Button(activity);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextSize(12);
        view.setOnClickListener(v -> action.run());
        operationControls.add(view);
        return view;
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.parseColor(bold ? "#F4F7F8" : "#BAC4CC"));
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.HORIZONTAL);
        return view;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) { return Math.round(activity.getResources().getDisplayMetrics().density * value); }
}
