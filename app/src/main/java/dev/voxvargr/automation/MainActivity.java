package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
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
import android.provider.Telephony;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSIONS = 7;
    private static final int REQUEST_IMPORT_SETTINGS = 8;
    private static final long COOLING_BOOST_HOLD_MS = 10_000L;
    private static final long COOLING_BOOST_UI_TICK_MS = 250L;
    private static final int DEFAULT_WORK_RULE_START_MINUTE = 8 * 60;
    private static final int DEFAULT_WORK_RULE_END_MINUTE = 17 * 60;
    private static final String GOOGLE_MESSAGES_PACKAGE =
            "com.google.android.apps.messaging";

    private static final String[] WORK_RULE_DAY_LABELS = {
            "Every day",
            "Weekdays",
            "Weekends"
    };
    private static final String[] WORK_RULE_DAY_VALUES = {
            "every",
            "weekdays",
            "weekends"
    };
    private static final String[] WORK_RULE_LOCATION_LABELS = {
            "Anywhere",
            "At saved Work places"
    };
    private static final String[] WORK_RULE_LOCATION_VALUES = {
            "anywhere",
            "work"
    };

    private LinearLayout root;
    private LinearLayout placesRoot;
    private LinearLayout redMagicContent;
    private LinearLayout workPhoneContent;
    private TextView redMagicHeaderText;
    private TextView workPhoneHeaderText;
    private TextView statusText;
    private EditText radiusInput;
    private EditText workPhoneDestinationInput;
    private EditText workPhoneBatteryThresholdInput;
    private Switch redMagicDeviceSwitch;
    private Switch workPhoneDeviceSwitch;
    private Switch redMagicCoolingSwitch;
    private Switch hideCoolingIconsSwitch;
    private Switch idlePumpSwitch;
    private Switch redMagicLightsSwitch;
    private Switch blockBatteryDrainRemindersSwitch;
    private Switch dashcamModeSwitch;
    private Switch vpnPrivateDnsSwitch;
    private Switch googleMessagesRcsSwitch;
    private TextView googleMessagesRcsNote;
    private Button coolingBoostButton;
    private Button notificationAccessButton;
    private Button testCallLightsButton;
    private Button testNotificationLightsButton;
    private Button testBreatheLightsButton;
    private Button workRuleStartButton;
    private Button workRuleEndButton;
    private Button chooseNotificationAppsButton;
    private Spinner workRuleDaySpinner;
    private Spinner workRuleLocationSpinner;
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    this::showLeaveDialog
            );
        }
        buildUi();
        engine.ensureRuntime(this, "app launch");
        runSilent(() -> engine.ensureSelfSurvivalSettings(this, "app launch"));
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        RedMagicNotificationListener.refreshBatteryWarningBlocking();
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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_SETTINGS
                || resultCode != RESULT_OK
                || data == null
                || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if ((data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
            try {
                getContentResolver().takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                );
            } catch (SecurityException ignored) {
            }
        }
        confirmSettingsImport(uri);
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
        toggles.addView(switchRow("Home / night / work quiet profiles",
                AutomationPrefs.ENABLED_CONTEXT, true));
        toggles.addView(switchRow("Truck volume", AutomationPrefs.ENABLED_TRUCK, true));
        vpnPrivateDnsSwitch = vpnPrivateDnsSwitchRow();
        toggles.addView(vpnPrivateDnsSwitch);
        dashcamModeSwitch = dashcamModeSwitchRow();
        toggles.addView(dashcamModeSwitch);
        toggles.addView(switchRow("Boot repair", AutomationPrefs.ENABLED_BOOT_REPAIR, true));
        toggles.addView(switchRow("Aneko pet", AutomationPrefs.ENABLED_ANEKO, false));
        root.addView(toggles);

        root.addView(redMagicPanel());
        root.addView(workPhonePanel());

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
        actions.addView(button("Share app + settings", v -> shareAppAndSettings()));
        actions.addView(button("Import settings", v -> chooseSettingsImport()));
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
        redMagicHeaderText.setOnClickListener(v -> {
            if (!RedMagicCoolingStatus.enabled(this)) {
                return;
            }
            boolean expanded = !AutomationPrefs.get(this)
                    .getBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, true);
            AutomationPrefs.get(this).edit()
                    .putBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, expanded)
                    .apply();
            refresh();
        });
        redMagicDeviceSwitch = redMagicDeviceSwitchRow();
        panel.addView(deviceHeader(redMagicHeaderText, redMagicDeviceSwitch));

        redMagicContent = new LinearLayout(this);
        redMagicContent.setOrientation(LinearLayout.VERTICAL);
        redMagicCoolingSwitch = switchRow("Cooling", AutomationPrefs.ENABLED_COOLING, true);
        hideCoolingIconsSwitch = switchRow("Hide cooling status icons",
                AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true);
        idlePumpSwitch = switchRow("Keep pump on low", AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true);
        blockBatteryDrainRemindersSwitch = switchRow(
                "Hide repeated app battery-drain reminders",
                AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS,
                true
        );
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
        redMagicContent.addView(redMagicCoolingSwitch);
        redMagicContent.addView(hideCoolingIconsSwitch);
        redMagicContent.addView(idlePumpSwitch);
        redMagicContent.addView(blockBatteryDrainRemindersSwitch);
        redMagicContent.addView(redMagicLightsSwitch);
        redMagicContent.addView(coolingBoostButton);
        redMagicContent.addView(notificationAccessButton);
        redMagicContent.addView(testCallLightsButton);
        redMagicContent.addView(testNotificationLightsButton);
        redMagicContent.addView(testBreatheLightsButton);
        panel.addView(redMagicContent);
        return panel;
    }

    private LinearLayout workPhonePanel() {
        ensureWorkPhoneRuleDefaults();
        SharedPreferences prefs = AutomationPrefs.get(this);
        LinearLayout panel = panel();

        workPhoneHeaderText = text("", 18, "#F4F7F8", true);
        workPhoneHeaderText.setOnClickListener(v -> {
            if (!prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)) {
                return;
            }
            boolean expanded = !prefs.getBoolean(
                    AutomationPrefs.WORK_PHONE_SECTION_EXPANDED,
                    true
            );
            prefs.edit()
                    .putBoolean(AutomationPrefs.WORK_PHONE_SECTION_EXPANDED, expanded)
                    .apply();
            refresh();
        });
        workPhoneDeviceSwitch = workPhoneDeviceSwitchRow();
        panel.addView(deviceHeader(workPhoneHeaderText, workPhoneDeviceSwitch));

        workPhoneContent = new LinearLayout(this);
        workPhoneContent.setOrientation(LinearLayout.VERTICAL);

        TextView destinationLabel = text("Forward alerts to", 14, "#BAC4CC", false);
        destinationLabel.setPadding(0, dp(6), 0, dp(3));
        workPhoneContent.addView(destinationLabel);
        workPhoneDestinationInput = settingInput(
                "Destination phone number",
                android.text.InputType.TYPE_CLASS_PHONE
        );
        workPhoneDestinationInput.setText(prefs.getString(
                AutomationPrefs.WORK_FORWARD_DESTINATION,
                ""
        ));
        workPhoneContent.addView(workPhoneDestinationInput, matchWrap());

        workPhoneContent.addView(switchRow(
                "Forward missed-call alerts",
                AutomationPrefs.WORK_FORWARD_MISSED_CALLS,
                true
        ));
        workPhoneContent.addView(switchRow(
                "Forward incoming carrier SMS",
                AutomationPrefs.WORK_FORWARD_SMS,
                true
        ));
        googleMessagesRcsSwitch = switchRow(
                "Include Google Messages RCS (best effort)",
                AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                false
        );
        workPhoneContent.addView(googleMessagesRcsSwitch);
        googleMessagesRcsNote = text("", 13, "#BAC4CC", false);
        googleMessagesRcsNote.setPadding(0, 0, 0, dp(6));
        workPhoneContent.addView(googleMessagesRcsNote);
        updateGoogleMessagesRcsControl();
        workPhoneContent.addView(switchRow(
                "Forward selected app notifications",
                AutomationPrefs.WORK_FORWARD_NOTIFICATIONS,
                false
        ));
        chooseNotificationAppsButton = button(
                "Choose notification apps",
                v -> chooseNotificationApps()
        );
        workPhoneContent.addView(chooseNotificationAppsButton);
        updateNotificationAppsButton();

        workPhoneContent.addView(switchRow(
                "Send battery updates",
                AutomationPrefs.WORK_FORWARD_BATTERY,
                true
        ));
        TextView batteryLabel = text("Send when battery is below (%)", 14, "#BAC4CC", false);
        batteryLabel.setPadding(0, dp(6), 0, dp(3));
        workPhoneContent.addView(batteryLabel);
        workPhoneBatteryThresholdInput = settingInput(
                "50",
                android.text.InputType.TYPE_CLASS_NUMBER
        );
        workPhoneBatteryThresholdInput.setText(String.valueOf(prefs.getInt(
                AutomationPrefs.WORK_FORWARD_BATTERY_THRESHOLD,
                50
        )));
        workPhoneContent.addView(workPhoneBatteryThresholdInput, matchWrap());
        workPhoneContent.addView(button("Save number & limit", v -> saveWorkPhoneBasics()));

        workPhoneContent.addView(switchRow(
                "Do not forward",
                AutomationPrefs.WORK_FORWARD_RULE_ENABLED,
                false
        ));
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        workRuleStartButton = button("", v -> chooseWorkRuleTime(true));
        workRuleEndButton = button("", v -> chooseWorkRuleTime(false));
        timeRow.addView(workRuleStartButton, weight());
        timeRow.addView(workRuleEndButton, weight());
        workPhoneContent.addView(timeRow);
        updateWorkRuleTimeButtons();

        TextView dayLabel = text("Days", 14, "#BAC4CC", false);
        dayLabel.setPadding(0, dp(7), 0, dp(2));
        workPhoneContent.addView(dayLabel);
        workRuleDaySpinner = settingSpinner(WORK_RULE_DAY_LABELS);
        workRuleDaySpinner.setSelection(valueIndex(
                WORK_RULE_DAY_VALUES,
                prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE, "weekdays")
        ));
        workRuleDaySpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putString(
                        AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE,
                        WORK_RULE_DAY_VALUES[position]
                ).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        workPhoneContent.addView(workRuleDaySpinner, matchWrap());

        TextView locationLabel = text("Location", 14, "#BAC4CC", false);
        locationLabel.setPadding(0, dp(7), 0, dp(2));
        workPhoneContent.addView(locationLabel);
        workRuleLocationSpinner = settingSpinner(WORK_RULE_LOCATION_LABELS);
        workRuleLocationSpinner.setSelection(valueIndex(
                WORK_RULE_LOCATION_VALUES,
                prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE, "work")
        ));
        workRuleLocationSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String selected = WORK_RULE_LOCATION_VALUES[position];
                String previous = prefs.getString(
                        AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE,
                        WorkPhonePolicy.DEFAULT_RULE_LOCATION_MODE
                );
                if (selected.equals(previous)) {
                    return;
                }
                prefs.edit().putString(
                        AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE,
                        selected
                ).apply();
                reconcileWorkPlaceTracking("work rule location changed");
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        workPhoneContent.addView(workRuleLocationSpinner, matchWrap());

        TextView quietProfileNote = text(
                "Home + night quiet behavior stays under the standard quiet-profiles switch above.",
                13,
                "#BAC4CC",
                false
        );
        quietProfileNote.setPadding(0, dp(9), 0, dp(5));
        workPhoneContent.addView(quietProfileNote);

        workPhoneContent.addView(button("Grant SMS permissions", v -> requestWorkPhonePermissions()));
        workPhoneContent.addView(button("Notification access", v ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
        workPhoneContent.addView(button("Refresh work location", v ->
                engine.startWorkLocationRefresh(this, "work phone settings")));
        workPhoneContent.addView(button("Send test now", v -> sendWorkPhoneTest()));

        panel.addView(workPhoneContent);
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
            if (AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS.equals(key)
                    && isChecked) {
                RedMagicNotificationListener.refreshBatteryWarningBlocking();
                if (!notificationListenerAccessGranted()) {
                    Toast.makeText(
                            this,
                            "Grant notification access below so Vox Automation can hide these reminders",
                            Toast.LENGTH_LONG
                    ).show();
                }
            }
            if (AutomationPrefs.ENABLED_CONTEXT.equals(key) && isChecked) {
                engine.applyContextProfiles(this, "settings");
            }
            if (AutomationPrefs.ENABLED_CONTEXT.equals(key)) {
                reconcilePlaceTracking("quiet profiles changed", false);
            }
            if (AutomationPrefs.WORK_FORWARD_BATTERY.equals(key)
                    || AutomationPrefs.WORK_FORWARD_RULE_ENABLED.equals(key)) {
                reconcileWorkPlaceTracking("work phone rule changed");
            }
            refresh();
        });
        return sw;
    }

    private Switch redMagicDeviceSwitchRow() {
        Switch sw = new Switch(this);
        sw.setText("");
        sw.setContentDescription("Enable RedMagic 11 Pro controls");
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

    private Switch workPhoneDeviceSwitchRow() {
        Switch sw = new Switch(this);
        sw.setText("");
        sw.setContentDescription("Enable Work phone forwarding");
        sw.setTextColor(color("#F4F7F8"));
        sw.setTextSize(16);
        sw.setPadding(dp(8), dp(4), 0, dp(4));
        sw.setChecked(AutomationPrefs.get(this).getBoolean(
                AutomationPrefs.ENABLED_DEVICE_WORK_PHONE,
                false
        ));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) {
                return;
            }
            SharedPreferences.Editor editor = AutomationPrefs.get(this).edit()
                    .putBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, isChecked)
                    .putBoolean(AutomationPrefs.WORK_PHONE_SECTION_EXPANDED, isChecked)
                    .putBoolean(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, false)
                    .remove(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS);
            editor.apply();
            if (isChecked) {
                engine.ensureRuntime(this, "work phone enabled");
                engine.startWorkLocationRefresh(this, "work phone enabled");
            } else {
                reconcilePlaceTracking("work phone disabled", false);
            }
            refresh();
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
                .putBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, true)
                .apply();
        coolingBoostBlockedUntilMs = System.currentTimeMillis() + 1500L;
        AutomationPrefs.log(this, "RedMagic device controls enabled for " + deviceSummary() + ".");
        if (AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_COOLING)) {
            startCooling(CoolingService.ACTION_START);
        }
        if (AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false)) {
            startLights(RedMagicLightsService.ACTION_START);
        }
        RedMagicNotificationListener.refreshBatteryWarningBlocking();
        refresh();
        new Handler(Looper.getMainLooper()).postDelayed(this::refresh, 1600L);
    }

    private void disableRedMagicDevice() {
        AutomationPrefs.get(this).edit()
                .putBoolean(AutomationPrefs.ENABLED_DEVICE_REDMAGIC, false)
                .putBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, false)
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
        boolean workPhone = prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false);
        String lastLog = prefs.getString(AutomationPrefs.LAST_LOG, "");
        statusText.setText("Home " + yesNo(home)
                + "  Work " + yesNo(work)
                + "  Night " + yesNo(night)
                + "  Auto " + yesNo(androidAuto)
                + "  VPN " + yesNo(vpnActive)
                + "  Dashcam " + yesNo(dashcamMode)
                + "  Work phone " + yesNo(workPhone)
                + "\n" + lastLog);
        setSwitchChecked(vpnPrivateDnsSwitch, vpnPrivateDns);
        setSwitchChecked(dashcamModeSwitch, dashcamMode);
        if (dashcamModeSwitch != null) {
            dashcamModeSwitch.setEnabled(!dashcamSwitching);
            dashcamModeSwitch.setText(dashcamSwitching ? "Dashcam mode - switching" : "Dashcam mode");
        }
        updateRedMagicSection(cooling, redMagic);
        updateWorkPhoneSection(workPhone);
        refreshPlaces();
    }

    private void updateRedMagicSection(boolean coolingEnabled, boolean redMagicEnabled) {
        boolean expanded = AutomationPrefs.get(this)
                .getBoolean(AutomationPrefs.REDMAGIC_SECTION_EXPANDED, true);
        boolean contentVisible = redMagicEnabled && expanded;
        if (redMagicHeaderText != null) {
            redMagicHeaderText.setText("RedMagic 11 Pro controls " + (contentVisible ? "v" : ">"));
            redMagicHeaderText.setContentDescription(
                    "RedMagic 11 Pro controls, "
                            + (redMagicEnabled ? "enabled" : "disabled")
                            + (contentVisible ? ", expanded" : ", collapsed")
            );
        }
        if (redMagicContent != null) {
            redMagicContent.setVisibility(contentVisible ? View.VISIBLE : View.GONE);
        }
        setSwitchChecked(redMagicDeviceSwitch, redMagicEnabled);
        setSwitchChecked(redMagicCoolingSwitch, coolingEnabled);
        updateDependentSwitch(redMagicCoolingSwitch, redMagicEnabled);
        boolean active = coolingEnabled && redMagicEnabled;
        updateDependentSwitch(hideCoolingIconsSwitch, active);
        updateDependentSwitch(idlePumpSwitch, active);
        boolean blockBatteryDrainReminders = AutomationPrefs.enabled(
                this,
                AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS,
                true
        );
        setSwitchChecked(blockBatteryDrainRemindersSwitch, blockBatteryDrainReminders);
        updateDependentSwitch(blockBatteryDrainRemindersSwitch, redMagicEnabled);
        updateDependentSwitch(redMagicLightsSwitch, redMagicEnabled);
        updateButtonEnabled(coolingBoostButton,
                active && System.currentTimeMillis() >= coolingBoostBlockedUntilMs);
        updateCoolingBoostButton();
        boolean lightsActive = redMagicEnabled
                && AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false);
        boolean batteryReminderBlockingActive = redMagicEnabled && blockBatteryDrainReminders;
        if (notificationAccessButton != null) {
            notificationAccessButton.setText(notificationListenerAccessGranted()
                    ? "Notification access: granted"
                    : "Grant notification access");
        }
        updateButtonEnabled(notificationAccessButton,
                lightsActive || batteryReminderBlockingActive);
        updateButtonEnabled(testCallLightsButton, lightsActive);
        updateButtonEnabled(testNotificationLightsButton, lightsActive);
        updateButtonEnabled(testBreatheLightsButton, lightsActive);
    }

    private void updateWorkPhoneSection(boolean workPhoneEnabled) {
        boolean expanded = AutomationPrefs.get(this)
                .getBoolean(AutomationPrefs.WORK_PHONE_SECTION_EXPANDED, true);
        boolean contentVisible = workPhoneEnabled && expanded;
        if (workPhoneHeaderText != null) {
            workPhoneHeaderText.setText("Work phone forwarding " + (contentVisible ? "v" : ">"));
            workPhoneHeaderText.setContentDescription(
                    "Work phone forwarding, "
                            + (workPhoneEnabled ? "enabled" : "disabled")
                            + (contentVisible ? ", expanded" : ", collapsed")
            );
        }
        if (workPhoneContent != null) {
            workPhoneContent.setVisibility(contentVisible ? View.VISIBLE : View.GONE);
        }
        setSwitchChecked(workPhoneDeviceSwitch, workPhoneEnabled);
        updateGoogleMessagesRcsControl();
        updateWorkRuleTimeButtons();
        updateNotificationAppsButton();
    }

    private void updateGoogleMessagesRcsControl() {
        if (googleMessagesRcsSwitch == null || googleMessagesRcsNote == null) {
            return;
        }
        SharedPreferences prefs = AutomationPrefs.get(this);
        boolean requested = prefs.getBoolean(
                AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                false
        );
        boolean installed = googleMessagesInstalledAndEnabled();
        boolean defaultSmsApp = installed && googleMessagesIsDefaultSmsApp();
        boolean receiveSmsGranted = checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                == PackageManager.PERMISSION_GRANTED;
        boolean sendSmsGranted = checkSelfPermission(Manifest.permission.SEND_SMS)
                == PackageManager.PERMISSION_GRANTED;
        boolean smsPermissionsGranted = receiveSmsGranted && sendSmsGranted;
        boolean notificationAccessGranted = notificationListenerAccessGranted();
        boolean available = installed
                && defaultSmsApp
                && smsPermissionsGranted
                && notificationAccessGranted;

        // A saved choice may migrate to a phone that is not ready yet. Show the effective state,
        // but keep it visible and revocable until all prerequisites become available.
        setSwitchChecked(googleMessagesRcsSwitch, requested);
        updateDependentSwitch(googleMessagesRcsSwitch, available || requested);
        if (available) {
            googleMessagesRcsNote.setText(requested
                    ? "Active for Google Messages notification previews. The forwarded copy is "
                            + "carrier SMS; hidden preview text may be unavailable."
                    : "Available because Google Messages is installed and is the default texting "
                            + "app. Notification access is also required.");
            googleMessagesRcsNote.setTextColor(color(requested ? "#A8D5BA" : "#BAC4CC"));
        } else if (!installed) {
            googleMessagesRcsNote.setText(requested
                    ? "Inactive: Google Messages is not installed or enabled. The saved choice "
                            + "will activate only after it is installed and set as default."
                    : "Unavailable: install and enable Google Messages, then set it as the "
                            + "default texting app.");
            googleMessagesRcsNote.setTextColor(color("#D6A875"));
        } else if (!defaultSmsApp) {
            googleMessagesRcsNote.setText(requested
                    ? "Inactive: Google Messages is not the default texting app. The saved choice "
                            + "will activate only after it becomes the default."
                    : "Unavailable: set Google Messages as the default texting app to enable "
                            + "best-effort RCS forwarding.");
            googleMessagesRcsNote.setTextColor(color("#D6A875"));
        } else if (!smsPermissionsGranted) {
            googleMessagesRcsNote.setText(requested
                    ? "Inactive: receive- and send-SMS permissions are needed to distinguish "
                            + "carrier SMS and send the forwarded copy. The saved choice will "
                            + "activate after both permissions are granted."
                    : "Unavailable: grant SMS permissions to separate carrier SMS from RCS and "
                            + "send the forwarded copy.");
            googleMessagesRcsNote.setTextColor(color("#D6A875"));
        } else {
            googleMessagesRcsNote.setText(requested
                    ? "Inactive: notification access is required to read Google Messages "
                            + "previews. The saved choice remains selected and can be turned off."
                    : "Unavailable: grant notification access to enable best-effort Google "
                            + "Messages RCS forwarding.");
            googleMessagesRcsNote.setTextColor(color("#D6A875"));
        }
    }

    @SuppressWarnings("deprecation")
    private boolean googleMessagesInstalledAndEnabled() {
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(
                    GOOGLE_MESSAGES_PACKAGE,
                    PackageManager.MATCH_DISABLED_COMPONENTS
            );
            return info.enabled;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    private boolean googleMessagesIsDefaultSmsApp() {
        try {
            return GOOGLE_MESSAGES_PACKAGE.equals(Telephony.Sms.getDefaultSmsPackage(this));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean notificationListenerAccessGranted() {
        try {
            String enabled = Settings.Secure.getString(
                    getContentResolver(),
                    "enabled_notification_listeners"
            );
            if (enabled == null || enabled.length() == 0) {
                return false;
            }
            for (String flattened : enabled.split(":")) {
                ComponentName component = ComponentName.unflattenFromString(flattened);
                if (component != null && getPackageName().equals(component.getPackageName())) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private void ensureWorkPhoneRuleDefaults() {
        SharedPreferences prefs = AutomationPrefs.get(this);
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        if (!prefs.contains(AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE)) {
            editor.putInt(
                    AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE,
                    DEFAULT_WORK_RULE_START_MINUTE
            );
            changed = true;
        }
        if (!prefs.contains(AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE)) {
            editor.putInt(
                    AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE,
                    DEFAULT_WORK_RULE_END_MINUTE
            );
            changed = true;
        }
        if (!prefs.contains(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE)) {
            editor.putString(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE, "weekdays");
            changed = true;
        }
        if (!prefs.contains(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE)) {
            editor.putString(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE, "work");
            changed = true;
        }
        if (changed) {
            editor.apply();
        }
    }

    private void saveWorkPhoneBasics() {
        String destination = workPhoneDestinationInput == null
                ? ""
                : workPhoneDestinationInput.getText().toString().trim();
        int threshold = 50;
        if (workPhoneBatteryThresholdInput != null) {
            try {
                threshold = Integer.parseInt(
                        workPhoneBatteryThresholdInput.getText().toString().trim()
                );
            } catch (NumberFormatException ignored) {
            }
        }
        threshold = Math.max(1, Math.min(100, threshold));
        AutomationPrefs.get(this).edit()
                .putString(AutomationPrefs.WORK_FORWARD_DESTINATION, destination)
                .putInt(AutomationPrefs.WORK_FORWARD_BATTERY_THRESHOLD, threshold)
                .apply();
        if (workPhoneBatteryThresholdInput != null) {
            workPhoneBatteryThresholdInput.setText(String.valueOf(threshold));
        }
        Toast.makeText(
                this,
                destination.length() == 0
                        ? "Destination cleared; forwarding is paused"
                        : "Work phone number and battery limit saved",
                Toast.LENGTH_SHORT
        ).show();
    }

    private void chooseWorkRuleTime(boolean start) {
        SharedPreferences prefs = AutomationPrefs.get(this);
        String key = start
                ? AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE
                : AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE;
        int fallback = start ? DEFAULT_WORK_RULE_START_MINUTE : DEFAULT_WORK_RULE_END_MINUTE;
        int minuteOfDay = prefs.getInt(key, fallback);
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    prefs.edit().putInt(key, hourOfDay * 60 + minute).apply();
                    updateWorkRuleTimeButtons();
                },
                minuteOfDay / 60,
                minuteOfDay % 60,
                true
        );
        dialog.setTitle(start ? "Do not forward from" : "Resume forwarding at");
        dialog.show();
    }

    private void updateWorkRuleTimeButtons() {
        SharedPreferences prefs = AutomationPrefs.get(this);
        int start = prefs.getInt(
                AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE,
                DEFAULT_WORK_RULE_START_MINUTE
        );
        int end = prefs.getInt(
                AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE,
                DEFAULT_WORK_RULE_END_MINUTE
        );
        if (workRuleStartButton != null) {
            workRuleStartButton.setText("Start " + formatMinuteOfDay(start));
        }
        if (workRuleEndButton != null) {
            workRuleEndButton.setText("End " + formatMinuteOfDay(end));
        }
    }

    private String formatMinuteOfDay(int minuteOfDay) {
        int normalized = Math.floorMod(minuteOfDay, 24 * 60);
        return String.format(Locale.US, "%02d:%02d", normalized / 60, normalized % 60);
    }

    private int valueIndex(String[] values, String selected) {
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(selected)) {
                return i;
            }
        }
        return 0;
    }

    private void chooseNotificationApps() {
        PackageManager packageManager = getPackageManager();
        String defaultSmsPackage = Telephony.Sms.getDefaultSmsPackage(this);
        Set<String> saved = AutomationPrefs.get(this).getStringSet(
                AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES,
                null
        );
        HashSet<String> selected = saved == null
                ? new HashSet<>()
                : new HashSet<>(saved);
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = packageManager.queryIntentActivities(launcherIntent, 0);
        ArrayList<NotificationAppChoice> choices = new ArrayList<>();
        HashSet<String> seenPackages = new HashSet<>();
        for (ResolveInfo info : resolved) {
            if (info.activityInfo == null) {
                continue;
            }
            String packageName = info.activityInfo.packageName;
            if (packageName == null
                    || packageName.equals(getPackageName())
                    || packageName.equals(defaultSmsPackage)
                    || !seenPackages.add(packageName)) {
                continue;
            }
            CharSequence loadedLabel = info.loadLabel(packageManager);
            String label = loadedLabel == null || loadedLabel.length() == 0
                    ? packageName
                    : loadedLabel.toString();
            choices.add(new NotificationAppChoice(label, packageName));
        }
        // Keep imported choices even when the matching app has not been installed yet. The user
        // can explicitly uncheck these placeholders; merely opening and saving the picker must
        // not erase future-phone selections.
        for (String packageName : selected) {
            if (packageName == null
                    || packageName.equals(getPackageName())
                    || packageName.equals(defaultSmsPackage)
                    || !seenPackages.add(packageName)) {
                continue;
            }
            choices.add(new NotificationAppChoice(
                    "Not installed or no launcher",
                    packageName
            ));
        }
        Collections.sort(choices, (first, second) -> {
            int labelOrder = first.label.compareToIgnoreCase(second.label);
            return labelOrder != 0
                    ? labelOrder
                    : first.packageName.compareTo(second.packageName);
        });
        if (choices.isEmpty()) {
            Toast.makeText(this, "No launchable apps found", Toast.LENGTH_SHORT).show();
            return;
        }

        String[] labels = new String[choices.size()];
        boolean[] checked = new boolean[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            NotificationAppChoice choice = choices.get(i);
            labels[i] = choice.label + "\n" + choice.packageName;
            checked[i] = selected.contains(choice.packageName);
        }

        new AlertDialog.Builder(this)
                .setTitle("Forward notifications from")
                .setMultiChoiceItems(labels, checked,
                        (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Save", (dialog, which) -> {
                    HashSet<String> updated = new HashSet<>();
                    for (int i = 0; i < choices.size(); i++) {
                        if (checked[i]) {
                            updated.add(choices.get(i).packageName);
                        }
                    }
                    AutomationPrefs.get(this).edit()
                            .putStringSet(
                                    AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES,
                                    updated
                            )
                            .apply();
                    updateNotificationAppsButton();
                    Toast.makeText(
                            this,
                            updated.size() + " notification apps selected",
                            Toast.LENGTH_SHORT
                    ).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateNotificationAppsButton() {
        if (chooseNotificationAppsButton == null) {
            return;
        }
        Set<String> selected = AutomationPrefs.get(this).getStringSet(
                AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES,
                null
        );
        int count = selected == null ? 0 : selected.size();
        chooseNotificationAppsButton.setText(
                count == 0
                        ? "Choose notification apps (none selected)"
                        : "Choose notification apps (" + count + " selected)"
        );
    }

    private void reconcileWorkPlaceTracking(String reason) {
        AutomationPrefs.get(this).edit()
                .putBoolean(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, false)
                .remove(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS)
                .apply();
        reconcilePlaceTracking(reason, true);
    }

    private void reconcilePlaceTracking(String reason, boolean refreshWorkPresence) {
        if (engine.placeTrackingNeeded(this)) {
            engine.registerPlaces(this);
            if (refreshWorkPresence && AutomationPrefs.get(this).getBoolean(
                    AutomationPrefs.ENABLED_DEVICE_WORK_PHONE,
                    false
            )) {
                engine.startWorkLocationRefresh(this, reason);
            }
            return;
        }
        engine.unregisterPlaces(this, PlaceStore.load(this));
    }

    private void sendWorkPhoneTest() {
        Toast.makeText(this, "Sending work phone test", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            WorkPhoneForwarder.SendResult result = WorkPhoneForwarder.sendTest(this);
            runOnUiThread(() -> {
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                refresh();
            });
        }, "vox-work-phone-test").start();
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
                engine.unregisterPlaces(this, Collections.singletonList(place));
                PlaceStore.remove(this, place.id);
                reconcileWorkPlaceTracking("place removed");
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
        if (RedMagicCoolingStatus.enabled(this)) {
            addMissing(permissions, Manifest.permission.READ_PHONE_STATE);
        }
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

    private void requestWorkPhonePermissions() {
        ArrayList<String> permissions = new ArrayList<>();
        addMissing(permissions, Manifest.permission.RECEIVE_SMS);
        addMissing(permissions, Manifest.permission.SEND_SMS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addMissing(permissions, Manifest.permission.POST_NOTIFICATIONS);
        }
        if (permissions.isEmpty()) {
            Toast.makeText(this, "Work phone permissions already granted", Toast.LENGTH_SHORT).show();
            return;
        }
        requestPermissions(permissions.toArray(new String[0]), REQUEST_PERMISSIONS);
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
        reconcileWorkPlaceTracking("place added");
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

    private void shareAppAndSettings() {
        Toast.makeText(this, "Preparing app and settings", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            SettingsTransfer.ExportResult result = SettingsTransfer.createExport(this);
            runOnUiThread(() -> {
                if (!result.success || result.shareIntent == null) {
                    Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                    return;
                }
                try {
                    startActivity(Intent.createChooser(result.shareIntent, "Share app + settings"));
                } catch (RuntimeException e) {
                    AutomationPrefs.log(this, "Settings share failed: " + e.getMessage());
                    Toast.makeText(this, "No app can share the export", Toast.LENGTH_LONG).show();
                }
            });
        }, "vox-settings-export").start();
    }

    private void chooseSettingsImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        SettingsTransfer.MIME_SETTINGS,
                        "application/json",
                        "application/octet-stream",
                        "text/json"
                })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_IMPORT_SETTINGS);
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "Settings picker failed: " + e.getMessage());
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmSettingsImport(Uri uri) {
        new AlertDialog.Builder(this)
                .setTitle("Import Vox Automation settings?")
                .setMessage("This replaces the saved configuration and places on this phone. "
                        + "RedMagic and Work phone device controls will remain disabled until "
                        + "you enable them here.")
                .setPositiveButton("Import", (dialog, which) -> importSettings(uri))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void importSettings(Uri uri) {
        boolean redMagicWasEnabled = RedMagicCoolingStatus.enabled(this);
        SharedPreferences beforeImport = AutomationPrefs.get(this);
        boolean vpnPrivateDnsWasEnabled = beforeImport.getBoolean(
                AutomationPrefs.ENABLED_VPN_PRIVATE_DNS,
                false
        );
        boolean vpnPrivateDnsWasManaged = beforeImport.getBoolean(
                AutomationPrefs.VPN_PRIVATE_DNS_MANAGED,
                false
        );
        Toast.makeText(this, "Importing settings", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            SettingsTransfer.ImportResult result = SettingsTransfer.importSettings(this, uri);
            if (result.success) {
                engine.reconcileRuntimeAfterSettingsImport(this);
                engine.registerPlaces(this);
                engine.ensureRuntime(this, "settings import");
            }
            runOnUiThread(() -> {
                if (!result.success) {
                    Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                    return;
                }
                if (redMagicWasEnabled) {
                    disableRedMagicDevice();
                }
                boolean vpnPrivateDnsEnabled = AutomationPrefs.get(this).getBoolean(
                        AutomationPrefs.ENABLED_VPN_PRIVATE_DNS,
                        false
                );
                if (!vpnPrivateDnsEnabled
                        && (vpnPrivateDnsWasEnabled || vpnPrivateDnsWasManaged)) {
                    startVpnPrivateDns(VpnPrivateDnsMonitorService.ACTION_STOP);
                }
                refresh();
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                recreate();
            });
        }, "vox-settings-import").start();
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

    private LinearLayout deviceHeader(TextView title, Switch masterSwitch) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(8));
        title.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title, weight());
        header.addView(masterSwitch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return header;
    }

    private EditText settingInput(String hint, int inputType) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(color("#F4F7F8"));
        input.setHintTextColor(color("#7E8A93"));
        input.setHint(hint);
        input.setInputType(inputType);
        input.setBackgroundColor(color("#2A3139"));
        input.setPadding(dp(10), dp(8), dp(10), dp(8));
        return input;
    }

    private Spinner settingSpinner(String[] labels) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                labels
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setBackgroundColor(color("#2A3139"));
        spinner.setPadding(dp(8), dp(3), dp(8), dp(3));
        return spinner;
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

    private static final class NotificationAppChoice {
        final String label;
        final String packageName;

        NotificationAppChoice(String label, String packageName) {
            this.label = label;
            this.packageName = packageName;
        }
    }

    @Override
    @android.annotation.SuppressLint("GestureBackNavigation")
    public void onBackPressed() {
        showLeaveDialog();
    }

    private void showLeaveDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Vox Automation")
                .setMessage("Leave settings?")
                .setPositiveButton("Close", (dialog, which) -> finish())
                .setNegativeButton("Stay", null)
                .show();
    }
}
