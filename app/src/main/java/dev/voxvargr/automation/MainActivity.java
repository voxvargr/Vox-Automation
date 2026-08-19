package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSIONS = 7;
    private static final long COOLING_BOOST_HOLD_MS = 10_000L;
    private static final long COOLING_BOOST_UI_TICK_MS = 250L;

    private LinearLayout root;
    private LinearLayout placesRoot;
    private LinearLayout redMagicContent;
    private TextView redMagicHeaderText;
    private TextView statusText;
    private EditText radiusInput;
    private Switch redMagicDeviceSwitch;
    private Switch redMagicCoolingSwitch;
    private Switch hideCoolingIconsSwitch;
    private Switch idlePumpSwitch;
    private Switch redMagicLightsSwitch;
    private Switch dashcamModeSwitch;
    private Switch vpnPrivateDnsSwitch;
    private Button coolingBoostButton;
    private Button notificationAccessButton;
    private Button testCallLightsButton;
    private Button testNotificationLightsButton;
    private Button testBreatheLightsButton;
    private boolean updatingSwitches;
    private long coolingBoostBlockedUntilMs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean coolingBoostUiRunning;
    private boolean coolingBoostHoldActive;
    private boolean coolingBoostHoldCancelled;
    private long coolingBoostHoldStartedMs;
    private final Runnable coolingBoostUiRunnable = new Runnable() {
        @Override
        public void run() {
            if (!coolingBoostUiRunning) {
                return;
            }
            updateCoolingBoostButton();
            uiHandler.postDelayed(this, COOLING_BOOST_UI_TICK_MS);
        }
    };
    private final Runnable cancelCoolingBoostRunnable = () -> {
        if (!coolingBoostHoldActive) {
            return;
        }
        coolingBoostHoldActive = false;
        coolingBoostHoldCancelled = true;
        if (coolingBoostButton != null) {
            coolingBoostButton.setPressed(false);
            coolingBoostButton.setText("Cooling boost");
        }
        startCooling(CoolingService.ACTION_CANCEL_BOOST);
        uiHandler.postDelayed(this::updateCoolingBoostButton, 100L);
    };
    private final AutomationEngine engine = new AutomationEngine();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        engine.ensureRuntime(this, "app launch");
        runSilent(() -> engine.ensureSelfSurvivalSettings(this, "app launch"));
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        coolingBoostUiRunning = true;
        uiHandler.removeCallbacks(coolingBoostUiRunnable);
        uiHandler.post(coolingBoostUiRunnable);
    }

    @Override
    protected void onPause() {
        coolingBoostUiRunning = false;
        uiHandler.removeCallbacks(coolingBoostUiRunnable);
        uiHandler.removeCallbacks(cancelCoolingBoostRunnable);
        coolingBoostHoldActive = false;
        coolingBoostHoldCancelled = false;
        if (coolingBoostButton != null) {
            coolingBoostButton.setPressed(false);
        }
        super.onPause();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(28));
        root.setBackgroundColor(color("#111418"));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        setContentView(scroll);

        TextView title = text("Vox Automation", 26, "#F4F7F8", true);
        title.setPadding(0, 0, 0, dp(4));
        root.addView(title);

        statusText = text("", 14, "#BAC4CC", false);
        statusText.setPadding(0, 0, 0, dp(14));
        root.addView(statusText);

        LinearLayout toggles = panel();
        toggles.addView(switchRow("Home / night / work", AutomationPrefs.ENABLED_CONTEXT, true));
        toggles.addView(switchRow("Truck volume", AutomationPrefs.ENABLED_TRUCK, true));
        vpnPrivateDnsSwitch = vpnPrivateDnsSwitchRow();
        toggles.addView(vpnPrivateDnsSwitch);
        dashcamModeSwitch = dashcamModeSwitchRow();
        toggles.addView(dashcamModeSwitch);
        toggles.addView(switchRow("Boot repair", AutomationPrefs.ENABLED_BOOT_REPAIR, true));
        toggles.addView(switchRow("Aneko pet", AutomationPrefs.ENABLED_ANEKO, false));
        root.addView(toggles);

        root.addView(redMagicPanel());

        LinearLayout actions = panel();
        actions.addView(button("Grant permissions", v -> requestNeededPermissions()));
        actions.addView(button("Battery exemption", v -> requestBatteryExemption()));
        actions.addView(button("Add dashcam widget", v -> requestDashcamWidget()));
        actions.addView(button("Register places", v -> {
            engine.registerPlaces(this);
            refresh();
        }));
        actions.addView(button("Check root", v -> runAsync("Root check", () -> {
            RootShell.ShellResult result = new RootShell().run("id", 3000);
            AutomationPrefs.log(this, "Root check exit " + result.exitCode + "\n" + result.output);
        })));
        actions.addView(button("VPN DNS check now", v -> {
            startVpnPrivateDns(VpnPrivateDnsMonitorService.ACTION_RECHECK);
            Toast.makeText(this, "VPN DNS check started", Toast.LENGTH_SHORT).show();
        }));
        actions.addView(button("Boot repair now", v -> runAsync("Boot repair", () -> engine.runBootRepair(this))));
        actions.addView(button("View logs", v -> showLogs()));
        root.addView(actions);

        LinearLayout placePanel = panel();
        TextView placeTitle = text("Places", 18, "#F4F7F8", true);
        placePanel.addView(placeTitle);
        radiusInput = new EditText(this);
        radiusInput.setText("250");
        radiusInput.setSingleLine(true);
        radiusInput.setTextColor(color("#F4F7F8"));
        radiusInput.setHintTextColor(color("#7E8A93"));
        radiusInput.setHint("Radius meters");
        radiusInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        radiusInput.setBackgroundColor(color("#2A3139"));
        radiusInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        placePanel.addView(radiusInput, matchWrap());
        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER);
        addRow.addView(button("Add home here", v -> addPlaceHere(Place.KIND_HOME)), weight());
        addRow.addView(button("Add work here", v -> addPlaceHere(Place.KIND_WORK)), weight());
        placePanel.addView(addRow);
        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER);
        pickRow.addView(button("Pick home on map", v -> openMapPicker(Place.KIND_HOME)), weight());
        pickRow.addView(button("Pick work on map", v -> openMapPicker(Place.KIND_WORK)), weight());
        placePanel.addView(pickRow);
        placesRoot = new LinearLayout(this);
        placesRoot.setOrientation(LinearLayout.VERTICAL);
        placePanel.addView(placesRoot);
        root.addView(placePanel);
    }

    private LinearLayout redMagicPanel() {
        LinearLayout panel = panel();
        redMagicHeaderText = text("", 18, "#F4F7F8", true);
        redMagicHeaderText.setPadding(0, 0, 0, dp(8));
        redMagicHeaderText.setOnClickListener(v -> {
            boolean expanded = !AutomationPrefs.get(this)
                    .getBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, true);
            AutomationPrefs.get(this).edit()
                    .putBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, expanded)
                    .apply();
            refresh();
        });
        panel.addView(redMagicHeaderText);

        redMagicContent = new LinearLayout(this);
        redMagicContent.setOrientation(LinearLayout.VERTICAL);
        redMagicDeviceSwitch = redMagicDeviceSwitchRow();
        redMagicCoolingSwitch = switchRow("Cooling", AutomationPrefs.ENABLED_COOLING, true);
        hideCoolingIconsSwitch = switchRow("Hide cooling status icons",
                AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true);
        idlePumpSwitch = switchRow("Keep pump on low", AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true);
        redMagicLightsSwitch = switchRow("Random breathing LEDs",
                AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false);
        coolingBoostButton = button("Cooling boost", v -> {
            startCooling(CoolingService.ACTION_MANUAL_BOOST);
            uiHandler.postDelayed(this::updateCoolingBoostButton, 100L);
        });
        coolingBoostButton.setOnTouchListener(this::handleCoolingBoostTouch);
        notificationAccessButton = button("Notification access", v ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        testCallLightsButton = button("Test call lights", v ->
                startLights(RedMagicLightsService.ACTION_TEST_CALL));
        testNotificationLightsButton = button("Test notification lights", v ->
                startLights(RedMagicLightsService.ACTION_TEST_NOTIFICATION));
        testBreatheLightsButton = button("Measure breathing", v ->
                startLights(RedMagicLightsService.ACTION_TEST_BREATHE));
        redMagicContent.addView(redMagicDeviceSwitch);
        redMagicContent.addView(redMagicCoolingSwitch);
        redMagicContent.addView(hideCoolingIconsSwitch);
        redMagicContent.addView(idlePumpSwitch);
        redMagicContent.addView(redMagicLightsSwitch);
        redMagicContent.addView(coolingBoostButton);
        redMagicContent.addView(notificationAccessButton);
        redMagicContent.addView(testCallLightsButton);
        redMagicContent.addView(testNotificationLightsButton);
        redMagicContent.addView(testBreatheLightsButton);
        panel.addView(redMagicContent);
        return panel;
    }

    private Switch switchRow(String label, String key, boolean defaultValue) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(color("#F4F7F8"));
        sw.setTextSize(16);
        sw.setPadding(0, dp(6), 0, dp(6));
        sw.setChecked(AutomationPrefs.get(this).getBoolean(key, defaultValue));
        sw.setOnCheckedChangeListener((CompoundButton buttonView, boolean isChecked) -> {
            if (updatingSwitches) {
                return;
            }
            AutomationPrefs.get(this).edit().putBoolean(key, isChecked).apply();
            if (AutomationPrefs.ENABLED_COOLING.equals(key)) {
                if (isChecked) {
                    startCooling(CoolingService.ACTION_START);
                } else {
                    startCooling(CoolingService.ACTION_STOP);
                }
            }
            if (AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS.equals(key)) {
                runSilent(() -> RedMagicCoolingStatus.applyIconPreferenceToCurrentHardware(this, "settings"));
            }
            if (AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP.equals(key)
                    && AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_COOLING)
                    && RedMagicCoolingStatus.enabled(this)) {
                startCooling(CoolingService.ACTION_START);
            }
            if (AutomationPrefs.ENABLED_REDMAGIC_LIGHTS.equals(key)) {
                if (isChecked) {
                    startLights(RedMagicLightsService.ACTION_START);
                } else {
                    startLights(RedMagicLightsService.ACTION_STOP);
                }
            }
            if (AutomationPrefs.ENABLED_CONTEXT.equals(key) && isChecked) {
                engine.registerPlaces(this);
                engine.applyContextProfiles(this, "settings");
            }
            refresh();
        });
        return sw;
    }

    private Switch redMagicDeviceSwitchRow() {
        Switch sw = new Switch(this);
        sw.setText("Enable RedMagic 11 Pro");
        sw.setTextColor(color("#F4F7F8"));
        sw.setTextSize(16);
        sw.setPadding(0, dp(6), 0, dp(6));
        sw.setChecked(RedMagicCoolingStatus.enabled(this));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) {
                return;
            }
            if (isChecked) {
                confirmEnableRedMagic();
            } else {
                disableRedMagicDevice();
            }
        });
        return sw;
    }

    private Switch dashcamModeSwitchRow() {
        Switch sw = new Switch(this);
        sw.setText("Dashcam mode");
        sw.setTextColor(color("#F4F7F8"));
        sw.setTextSize(16);
        sw.setPadding(0, dp(6), 0, dp(6));
        sw.setChecked(AutomationPrefs.get(this).getBoolean(AutomationPrefs.DASHCAM_MODE, false));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) {
                return;
            }
            sw.setEnabled(false);
            sw.setText("Dashcam mode - switching");
            new Thread(() -> {
                DashcamModeController.Result result = DashcamModeController.setEnabled(
                        this,
                        isChecked,
                        "app switch"
                );
                runOnUiThread(() -> {
                    Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show();
                    refresh();
                });
            }, "vox-dashcam-mode").start();
        });
        return sw;
    }

    private Switch vpnPrivateDnsSwitchRow() {
        Switch sw = new Switch(this);
        sw.setText("VPN Private DNS");
        sw.setTextColor(color("#F4F7F8"));
        sw.setTextSize(16);
        sw.setPadding(0, dp(6), 0, dp(6));
        sw.setChecked(AutomationPrefs.get(this)
                .getBoolean(AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) {
                return;
            }
            AutomationPrefs.get(this).edit()
                    .putBoolean(AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, isChecked)
                    .apply();
            startVpnPrivateDns(isChecked
                    ? VpnPrivateDnsMonitorService.ACTION_START
                    : VpnPrivateDnsMonitorService.ACTION_STOP);
            refresh();
        });
        return sw;
    }

    private void confirmEnableRedMagic() {
        new AlertDialog.Builder(this)
                .setTitle("Enable RedMagic controls?")
                .setMessage("This section sends root commands for RedMagic fan and liquid cooling hardware.\n\n"
                        + "Detected device:\n" + deviceSummary() + "\n\n"
                        + "Only enable this on the intended RedMagic device.")
                .setPositiveButton("Enable", (dialog, which) -> enableRedMagicDevice())
                .setNegativeButton("Cancel", (dialog, which) -> {
                    setSwitchChecked(redMagicDeviceSwitch, false);
                    refresh();
                })
                .setOnCancelListener(dialog -> {
                    setSwitchChecked(redMagicDeviceSwitch, false);
                    refresh();
                })
                .show();
    }

    private void enableRedMagicDevice() {
        AutomationPrefs.get(this).edit()
                .putBoolean(AutomationPrefs.ENABLED_DEVICE_REDMAGIC, true)
                .apply();
        coolingBoostBlockedUntilMs = System.currentTimeMillis() + 1500L;
        AutomationPrefs.log(this, "RedMagic device controls enabled for " + deviceSummary() + ".");
        if (AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_COOLING)) {
            startCooling(CoolingService.ACTION_START);
        }
        if (AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false)) {
            startLights(RedMagicLightsService.ACTION_START);
        }
        refresh();
        new Handler(Looper.getMainLooper()).postDelayed(this::refresh, 1600L);
    }

    private void disableRedMagicDevice() {
        AutomationPrefs.get(this).edit()
                .putBoolean(AutomationPrefs.ENABLED_DEVICE_REDMAGIC, false)
                .putInt(AutomationPrefs.COOLING_LEVEL, 0)
                .apply();
        stopService(new Intent(this, CoolingService.class));
        stopService(new Intent(this, RedMagicLightsService.class));
        runSilent(() -> {
            RootShell.ShellResult result = RedMagicCoolingStatus.runCommand(
                    RedMagicCoolingStatus.forceStopCommand(this),
                    5000
            );
            if (result.success) {
                AutomationPrefs.log(this, "RedMagic device controls disabled; pump and fan off.");
            } else {
                AutomationPrefs.log(this, "RedMagic disable cleanup failed: " + result.output);
            }
        });
        refresh();
    }

    private void setSwitchChecked(Switch sw, boolean checked) {
        if (sw == null) {
            return;
        }
        updatingSwitches = true;
        sw.setChecked(checked);
        updatingSwitches = false;
    }

    private void refresh() {
        SharedPreferences prefs = AutomationPrefs.get(this);
        boolean night = prefs.getBoolean(AutomationPrefs.NIGHT_MODE, false);
        boolean home = PlaceStore.insideAny(this, Place.KIND_HOME);
        boolean work = PlaceStore.insideAny(this, Place.KIND_WORK);
        boolean androidAuto = prefs.getBoolean(AutomationPrefs.ANDROID_AUTO_ACTIVE, false);
        boolean vpnActive = prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_ACTIVE, false);
        boolean vpnPrivateDns = prefs.getBoolean(AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false);
        boolean dashcamMode = prefs.getBoolean(AutomationPrefs.DASHCAM_MODE, false);
        boolean dashcamSwitching = prefs.getBoolean(AutomationPrefs.DASHCAM_MODE_SWITCHING, false);
        boolean cooling = prefs.getBoolean(AutomationPrefs.ENABLED_COOLING, true);
        boolean redMagic = RedMagicCoolingStatus.enabled(this);
        String lastLog = prefs.getString(AutomationPrefs.LAST_LOG, "");
        statusText.setText("Home " + yesNo(home)
                + "  Work " + yesNo(work)
                + "  Night " + yesNo(night)
                + "  Auto " + yesNo(androidAuto)
                + "  VPN " + yesNo(vpnActive)
                + "  Dashcam " + yesNo(dashcamMode)
                + "\n" + lastLog);
        setSwitchChecked(vpnPrivateDnsSwitch, vpnPrivateDns);
        setSwitchChecked(dashcamModeSwitch, dashcamMode);
        if (dashcamModeSwitch != null) {
            dashcamModeSwitch.setEnabled(!dashcamSwitching);
            dashcamModeSwitch.setText(dashcamSwitching ? "Dashcam mode - switching" : "Dashcam mode");
        }
        updateRedMagicSection(cooling, redMagic);
        refreshPlaces();
    }

    private void updateRedMagicSection(boolean coolingEnabled, boolean redMagicEnabled) {
        boolean expanded = AutomationPrefs.get(this)
                .getBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, true);
        if (redMagicHeaderText != null) {
            redMagicHeaderText.setText("RedMagic 11 Pro controls " + (expanded ? "v" : ">"));
        }
        if (redMagicContent != null) {
            redMagicContent.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }
        setSwitchChecked(redMagicDeviceSwitch, redMagicEnabled);
        setSwitchChecked(redMagicCoolingSwitch, coolingEnabled);
        updateDependentSwitch(redMagicCoolingSwitch, redMagicEnabled);
        boolean active = coolingEnabled && redMagicEnabled;
        updateDependentSwitch(hideCoolingIconsSwitch, active);
        updateDependentSwitch(idlePumpSwitch, active);
        updateDependentSwitch(redMagicLightsSwitch, redMagicEnabled);
        updateButtonEnabled(coolingBoostButton,
                active && System.currentTimeMillis() >= coolingBoostBlockedUntilMs);
        updateCoolingBoostButton();
        boolean lightsActive = redMagicEnabled
                && AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false);
        updateButtonEnabled(notificationAccessButton, lightsActive);
        updateButtonEnabled(testCallLightsButton, lightsActive);
        updateButtonEnabled(testNotificationLightsButton, lightsActive);
        updateButtonEnabled(testBreatheLightsButton, lightsActive);
    }

    private void updateDependentSwitch(Switch sw, boolean enabled) {
        if (sw == null) {
            return;
        }
        sw.setEnabled(enabled);
        sw.setTextColor(color(enabled ? "#F4F7F8" : "#7E8A93"));
        sw.setAlpha(enabled ? 1f : 0.5f);
    }

    private boolean handleCoolingBoostTouch(View view, MotionEvent event) {
        if (!view.isEnabled()) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                coolingBoostHoldStartedMs = System.currentTimeMillis();
                coolingBoostHoldCancelled = false;
                coolingBoostHoldActive = AutomationPrefs.get(this)
                        .getLong(AutomationPrefs.COOLING_BOOST_UNTIL_MS, 0L)
                        > coolingBoostHoldStartedMs;
                view.setPressed(true);
                if (coolingBoostHoldActive) {
                    uiHandler.removeCallbacks(cancelCoolingBoostRunnable);
                    uiHandler.postDelayed(cancelCoolingBoostRunnable, COOLING_BOOST_HOLD_MS);
                }
                updateCoolingBoostButton();
                return true;
            case MotionEvent.ACTION_UP:
                long heldMs = System.currentTimeMillis() - coolingBoostHoldStartedMs;
                boolean cancelled = coolingBoostHoldCancelled;
                coolingBoostHoldActive = false;
                coolingBoostHoldCancelled = false;
                uiHandler.removeCallbacks(cancelCoolingBoostRunnable);
                view.setPressed(false);
                updateCoolingBoostButton();
                if (!cancelled && heldMs < COOLING_BOOST_HOLD_MS) {
                    view.performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                coolingBoostHoldActive = false;
                coolingBoostHoldCancelled = false;
                uiHandler.removeCallbacks(cancelCoolingBoostRunnable);
                view.setPressed(false);
                updateCoolingBoostButton();
                return true;
            default:
                return true;
        }
    }

    private void updateCoolingBoostButton() {
        if (coolingBoostButton == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long boostUntilMs = AutomationPrefs.get(this)
                .getLong(AutomationPrefs.COOLING_BOOST_UNTIL_MS, 0L);
        if (coolingBoostHoldActive && boostUntilMs > now) {
            long remainingMs = Math.max(0L,
                    COOLING_BOOST_HOLD_MS - (now - coolingBoostHoldStartedMs));
            long seconds = Math.max(1L, (remainingMs + 999L) / 1000L);
            coolingBoostButton.setText("Hold to cancel  " + seconds + "s");
            coolingBoostButton.setContentDescription("Hold to cancel cooling boost, "
                    + seconds + " seconds remaining");
            return;
        }
        if (boostUntilMs > now) {
            long totalSeconds = (boostUntilMs - now + 999L) / 1000L;
            String countdown = String.format(Locale.US, "%d:%02d",
                    totalSeconds / 60L, totalSeconds % 60L);
            coolingBoostButton.setText("Cooling boost  " + countdown);
            coolingBoostButton.setContentDescription("Cooling boost, " + countdown + " remaining");
        } else {
            coolingBoostButton.setText("Cooling boost");
            coolingBoostButton.setContentDescription("Cooling boost");
        }
    }

    private void updateButtonEnabled(Button button, boolean enabled) {
        if (button == null) {
            return;
        }
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.45f);
    }

    private void refreshPlaces() {
        placesRoot.removeAllViews();
        List<Place> places = PlaceStore.load(this);
        if (places.isEmpty()) {
            TextView empty = text("No saved places", 14, "#BAC4CC", false);
            empty.setPadding(0, dp(8), 0, 0);
            placesRoot.addView(empty);
            return;
        }
        for (Place place : places) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, 0);
            String label = place.name + "  "
                    + String.format(Locale.US, "%.5f, %.5f", place.latitude, place.longitude)
                    + "  " + Math.round(place.radiusMeters) + "m"
                    + wifiLabel(place);
            TextView text = text(label, 13, "#F4F7F8", false);
            row.addView(text, weight());
            row.addView(compactButton("Wi-Fi", v -> chooseWifiForPlace(place)));
            row.addView(compactButton("Remove", v -> {
                PlaceStore.remove(this, place.id);
                engine.registerPlaces(this);
                engine.applyContextProfiles(this, "place removed");
                refresh();
            }));
            placesRoot.addView(row);
        }
    }

    private void openMapPicker(String kind) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions();
            return;
        }
        Intent intent = new Intent(this, MapPickerActivity.class)
                .putExtra(MapPickerActivity.EXTRA_KIND, kind)
                .putExtra(MapPickerActivity.EXTRA_RADIUS_METERS, radiusMeters());
        startActivity(intent);
    }

    private void requestNeededPermissions() {
        ArrayList<String> permissions = new ArrayList<>();
        addMissing(permissions, Manifest.permission.ACCESS_FINE_LOCATION);
        addMissing(permissions, Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addMissing(permissions, Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addMissing(permissions, Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addMissing(permissions, Manifest.permission.POST_NOTIFICATIONS);
        }
        addMissing(permissions, Manifest.permission.READ_PHONE_STATE);
        if (!permissions.isEmpty()) {
            requestPermissions(permissions.toArray(new String[0]), REQUEST_PERMISSIONS);
        } else {
            Toast.makeText(this, "Permissions already granted", Toast.LENGTH_SHORT).show();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        }
    }

    private void chooseWifiForPlace(Place place) {
        new AlertDialog.Builder(this)
                .setTitle("Wi-Fi for " + place.name)
                .setItems(new String[]{
                        "Current connected Wi-Fi",
                        "Scan nearby Wi-Fi",
                        "Pick from saved networks"
                }, (dialog, which) -> {
                    if (which == 0) {
                        attachCurrentWifi(place);
                    } else if (which == 1) {
                        scanWifiForPlace(place);
                    } else {
                        showSavedWifiChoices(place);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void attachCurrentWifi(Place place) {
        if (!hasWifiPickPermissions()) {
            requestNeededPermissions();
            return;
        }
        WifiFingerprint current = WifiFingerprint.current(this);
        if (!current.usable()) {
            Toast.makeText(this, "No connected Wi-Fi available", Toast.LENGTH_SHORT).show();
            return;
        }
        attachWifi(place, current);
    }

    private void scanWifiForPlace(Place place) {
        if (!hasWifiPickPermissions()) {
            requestNeededPermissions();
            return;
        }
        boolean scanStarted = WifiFingerprint.requestScan(this);
        Toast.makeText(this, scanStarted ? "Scanning Wi-Fi" : "Using recent Wi-Fi scan",
                Toast.LENGTH_SHORT).show();
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> showVisibleWifiChoices(place),
                scanStarted ? 2400L : 250L
        );
    }

    private boolean hasWifiPickPermissions() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return true;
    }

    private void showVisibleWifiChoices(Place place) {
        List<WifiFingerprint> networks = WifiFingerprint.visible(this);
        WifiFingerprint current = WifiFingerprint.current(this);
        if (current.usable() && !containsWifi(networks, current)) {
            networks.add(0, current);
        }
        if (networks.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("No visible Wi-Fi")
                    .setMessage("No nearby networks are available to attach to " + place.name + ".")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        showWifiList(place, "Attach nearby Wi-Fi to " + place.name, networks);
    }

    private void showSavedWifiChoices(Place place) {
        Toast.makeText(this, "Reading saved Wi-Fi", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<WifiFingerprint> networks = WifiFingerprint.savedNetworks(this);
            runOnUiThread(() -> {
                if (networks.isEmpty()) {
                    new AlertDialog.Builder(this)
                            .setTitle("No saved Wi-Fi found")
                            .setMessage("Root could not read saved Wi-Fi networks, or none are saved.")
                            .setPositiveButton("OK", null)
                            .show();
                    return;
                }
                showWifiList(place, "Attach saved Wi-Fi to " + place.name, networks);
            });
        }, "vox-saved-wifi").start();
    }

    private void showWifiList(Place place, String title, List<WifiFingerprint> networks) {
        String[] labels = new String[networks.size()];
        for (int i = 0; i < networks.size(); i++) {
            labels[i] = networks.get(i).label();
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels, (dialog, which) -> {
                    attachWifi(place, networks.get(which));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void attachWifi(Place place, WifiFingerprint wifi) {
        PlaceStore.attachWifi(this, place.id, wifi);
        engine.refreshWifiState(this, "Wi-Fi attached to " + place.name);
        AutomationPrefs.log(this, "Attached Wi-Fi " + wifi.label() + " to " + place.name + ".");
        Toast.makeText(this, "Wi-Fi attached", Toast.LENGTH_SHORT).show();
        refresh();
    }

    private boolean containsWifi(List<WifiFingerprint> networks, WifiFingerprint target) {
        for (WifiFingerprint wifi : networks) {
            if (wifi.bssid.length() > 0 && wifi.bssid.equals(target.bssid)) {
                return true;
            }
            if (wifi.ssid.length() > 0 && wifi.ssid.equals(target.ssid)) {
                return true;
            }
        }
        return false;
    }

    private String wifiLabel(Place place) {
        if (place.wifiSsid.length() == 0 && place.wifiBssid.length() == 0) {
            return "";
        }
        String label = place.wifiSsid.length() > 0 ? place.wifiSsid : place.wifiBssid;
        if (place.wifiSsid.length() > 0 && place.wifiBssid.length() > 0) {
            label = place.wifiSsid + " / " + place.wifiBssid;
        }
        return "\nWi-Fi: " + label;
    }

    private void addMissing(List<String> permissions, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(permission);
        }
    }

    private void requestBatteryExemption() {
        PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (power == null || power.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Already exempt", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:" + getPackageName()));
        startActivity(intent);
    }

    private void requestDashcamWidget() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "Add Dashcam mode from the launcher widget list",
                    Toast.LENGTH_LONG).show();
            return;
        }
        AppWidgetManager manager = getSystemService(AppWidgetManager.class);
        if (manager == null || !manager.isRequestPinAppWidgetSupported()) {
            Toast.makeText(this, "Add Dashcam mode from the launcher widget list",
                    Toast.LENGTH_LONG).show();
            return;
        }
        boolean requested = manager.requestPinAppWidget(
                new ComponentName(this, DashcamModeWidgetProvider.class),
                null,
                null
        );
        if (!requested) {
            Toast.makeText(this, "Open the launcher widget list to add Dashcam mode",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void addPlaceHere(String kind) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions();
            return;
        }
        LocationManager manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            Toast.makeText(this, "Location unavailable", Toast.LENGTH_SHORT).show();
            return;
        }
        Location last = bestLastLocation(manager);
        if (last != null) {
            addPlace(kind, last);
            return;
        }
        try {
            Criteria criteria = new Criteria();
            criteria.setAccuracy(Criteria.ACCURACY_FINE);
            manager.requestSingleUpdate(criteria, new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    addPlace(kind, location);
                }

                @Override
                public void onProviderEnabled(String provider) {
                }

                @Override
                public void onProviderDisabled(String provider) {
                }

                @Override
                public void onStatusChanged(String provider, int status, Bundle extras) {
                }
            }, getMainLooper());
            Toast.makeText(this, "Waiting for location", Toast.LENGTH_SHORT).show();
        } catch (SecurityException e) {
            requestNeededPermissions();
        } catch (RuntimeException e) {
            Toast.makeText(this, "Location request failed", Toast.LENGTH_SHORT).show();
        }
    }

    private Location bestLastLocation(LocationManager manager) {
        Location best = null;
        String[] providers = {
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
        };
        for (String provider : providers) {
            try {
                Location location = manager.getLastKnownLocation(provider);
                if (location != null && (best == null || location.getTime() > best.getTime())) {
                    best = location;
                }
            } catch (SecurityException ignored) {
            }
        }
        return best;
    }

    private void addPlace(String kind, Location location) {
        float radius = radiusMeters();
        Place place = PlaceStore.add(this, kind, location, radius);
        engine.registerPlaces(this);
        engine.applyContextProfiles(this, "place added");
        AutomationPrefs.log(this, "Added " + place.name + ".");
        Toast.makeText(this, place.name + " saved", Toast.LENGTH_SHORT).show();
        refresh();
    }

    private float radiusMeters() {
        try {
            return Math.max(50f, Math.min(3000f, Float.parseFloat(radiusInput.getText().toString())));
        } catch (NumberFormatException e) {
            return 250f;
        }
    }

    private void startCooling(String action) {
        Intent intent = new Intent(this, CoolingService.class).setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !CoolingService.ACTION_STOP.equals(action)) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "Cooling action failed: " + e.getMessage());
        }
    }

    private void startLights(String action) {
        RedMagicLightsService.start(this, action);
    }

    private void startVpnPrivateDns(String action) {
        Intent intent = new Intent(this, VpnPrivateDnsMonitorService.class).setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !VpnPrivateDnsMonitorService.ACTION_STOP.equals(action)) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "VPN Private DNS action failed: " + e.getMessage());
        }
    }

    private void runAsync(String title, Runnable runnable) {
        Toast.makeText(this, title + " started", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            runnable.run();
            runOnUiThread(() -> {
                Toast.makeText(this, title + " finished", Toast.LENGTH_SHORT).show();
                refresh();
            });
        }, "vox-ui-action").start();
    }

    private void runSilent(Runnable runnable) {
        new Thread(runnable, "vox-ui-silent-action").start();
    }

    private void showLogs() {
        String logs = AutomationPrefs.logs(this);
        if (logs.length() == 0) {
            logs = "No logs saved yet.";
        }
        TextView logText = text(logs, 12, "#F4F7F8", false);
        logText.setTextIsSelectable(true);
        logText.setPadding(dp(12), dp(12), dp(12), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(color("#111418"));
        scroll.addView(logText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        new AlertDialog.Builder(this)
                .setTitle("Saved logs")
                .setView(scroll)
                .setPositiveButton("Copy", (dialog, which) -> copyLogs())
                .setNeutralButton("Clear", (dialog, which) -> {
                    AutomationPrefs.clearLogs(this);
                    refresh();
                    Toast.makeText(this, "Logs cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void copyLogs() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            Toast.makeText(this, "Clipboard unavailable", Toast.LENGTH_SHORT).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Vox Automation logs",
                AutomationPrefs.logs(this)));
        Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show();
    }

    private LinearLayout panel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color("#1E242B"));
        bg.setCornerRadius(dp(8));
        panel.setBackground(bg);
        LinearLayout.LayoutParams params = matchWrap();
        params.setMargins(0, dp(10), 0, dp(4));
        panel.setLayoutParams(params);
        return panel;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(color("#111418"));
        button.setTextSize(13);
        button.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color("#27D0A2"));
        bg.setCornerRadius(dp(6));
        button.setBackground(bg);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = matchWrap();
        params.setMargins(dp(3), dp(5), dp(3), dp(5));
        button.setLayoutParams(params);
        return button;
    }

    private Button compactButton(String label, View.OnClickListener listener) {
        Button button = button(label, listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        params.setMargins(dp(8), dp(3), 0, dp(3));
        button.setLayoutParams(params);
        return button;
    }

    private TextView text(String value, int sp, String color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color(color));
        view.setIncludeFontPadding(true);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private String yesNo(boolean value) {
        return value ? "yes" : "no";
    }

    private String deviceSummary() {
        return Build.MANUFACTURER
                + " " + Build.MODEL
                + " / device " + Build.DEVICE
                + " / product " + Build.PRODUCT;
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private int color(String hex) {
        return Color.parseColor(hex);
    }

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setTitle("Vox Automation")
                .setMessage("Leave settings?")
                .setPositiveButton("Close", (dialog, which) -> super.onBackPressed())
                .setNegativeButton("Stay", null)
                .show();
    }
}
