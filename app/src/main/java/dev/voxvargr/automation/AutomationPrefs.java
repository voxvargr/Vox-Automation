package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class AutomationPrefs {
    static final String ENABLED_COOLING = "enabled_cooling";
    static final String ENABLED_CONTEXT = "enabled_context";
    static final String ENABLED_PLACE_VIBRATE = "enabled_place_vibrate";
    static final String ENABLED_TRUCK = "enabled_truck";
    static final String ENABLED_BOOT_REPAIR = "enabled_boot_repair";
    static final String ENABLED_ANEKO = "enabled_aneko";
    static final String ENABLED_DEVICE_REDMAGIC = "enabled_device_redmagic";
    static final String ENABLED_REDMAGIC_HIDE_COOLING_ICONS = "enabled_redmagic_hide_cooling_icons";
    static final String ENABLED_REDMAGIC_IDLE_PUMP = "enabled_redmagic_idle_pump";
    static final String ENABLED_REDMAGIC_LIGHTS = "enabled_redmagic_lights";
    static final String ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS =
            "enabled_redmagic_block_battery_drain_reminders";
    static final String ENABLED_VPN_PRIVATE_DNS = "enabled_vpn_private_dns";
    static final String ENABLED_DEVICE_WORK_PHONE = "enabled_device_work_phone";
    static final String REDMAGIC_SECTION_EXPANDED = "redmagic_section_expanded";
    static final String BRIGHTNESS_SECTION_EXPANDED = "brightness_section_expanded";
    static final String PIXEL_LIGHT_SECTION_EXPANDED = "pixel_light_section_expanded";
    static final String TAILSCALE_SECTION_EXPANDED = "tailscale_section_expanded";
    static final String CALL_TRANSCRIPTS_SECTION_EXPANDED =
            "call_transcripts_section_expanded";
    static final String PERMISSIONS_SECTION_EXPANDED = "permissions_section_expanded";
    static final String PLACES_SECTION_EXPANDED = "places_section_expanded";
    static final String WORK_PHONE_SECTION_EXPANDED = "work_phone_section_expanded";
    static final String WORK_FORWARD_DESTINATION = "work_forward_destination";
    static final String WORK_FORWARD_MISSED_CALLS = "work_forward_missed_calls";
    static final String WORK_FORWARD_SMS = "work_forward_sms";
    static final String WORK_FORWARD_GOOGLE_MESSAGES_RCS =
            "work_forward_google_messages_rcs";
    static final String WORK_FORWARD_NOTIFICATIONS = "work_forward_notifications";
    static final String WORK_FORWARD_NOTIFICATION_PACKAGES =
            "work_forward_notification_packages";
    static final String WORK_FORWARD_BATTERY = "work_forward_battery";
    static final String WORK_FORWARD_BATTERY_THRESHOLD = "work_forward_battery_threshold";
    static final String WORK_FORWARD_RULE_ENABLED = "work_forward_rule_enabled";
    static final String WORK_FORWARD_RULE_START_MINUTE = "work_forward_rule_start_minute";
    static final String WORK_FORWARD_RULE_END_MINUTE = "work_forward_rule_end_minute";
    static final String WORK_FORWARD_RULE_DAY_MODE = "work_forward_rule_day_mode";
    static final String WORK_FORWARD_RULE_LOCATION_MODE = "work_forward_rule_location_mode";
    static final String WORK_FORWARD_PRESENCE_KNOWN = "work_forward_presence_known";
    static final String WORK_FORWARD_PRESENCE_UPDATED_MS = "work_forward_presence_updated_ms";
    static final String WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT =
            "work_forward_last_battery_alert_percent";
    static final String WORK_FORWARD_LAST_BATTERY_ALERT_MS =
            "work_forward_last_battery_alert_ms";
    static final String WORK_FORWARD_RECENT_EVENT_HASHES = "work_forward_recent_event_hashes";
    static final String WORK_FORWARD_RECENT_CARRIER_SMS_BODY_HASHES =
            "work_forward_recent_carrier_sms_body_hashes";
    static final String WORK_FORWARD_CARRIER_SMS_HASH_SALT =
            "work_forward_carrier_sms_hash_salt";
    static final String WORK_FORWARD_IN_FLIGHT_SMS_BATCHES =
            "work_forward_in_flight_sms_batches";
    static final String WORK_FORWARD_LAST_STATUS = "work_forward_last_status";
    static final String NIGHT_MODE = "night_mode";
    static final String PLACES_JSON = "places_json";
    static final String LAST_LOG = "last_log";
    static final String LOG_HISTORY = "log_history";
    static final String COOLING_LEVEL = "cooling_level";
    static final String COOLING_BOOST_UNTIL_MS = "cooling_boost_until_ms";
    static final String TRUCK_ACTIVE = "truck_active";
    static final String ANDROID_AUTO_ACTIVE = "android_auto_active";
    static final String DASHCAM_MODE = "dashcam_mode";
    static final String DASHCAM_MODE_SWITCHING = "dashcam_mode_switching";
    static final String DASHCAM_ANDROID_AUTO_WAS_ENABLED = "dashcam_android_auto_was_enabled";
    static final String DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_SAVED =
            "dashcam_android_auto_access_snapshot_saved";
    static final String DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_VERSION =
            "dashcam_android_auto_access_snapshot_version";
    static final String DASHCAM_ANDROID_AUTO_NOTIFICATION_LISTENERS =
            "dashcam_android_auto_notification_listeners";
    static final String DASHCAM_ANDROID_AUTO_RUNTIME_PERMISSIONS =
            "dashcam_android_auto_runtime_permissions";
    static final String DASHCAM_ENABLED_AT_MS = "dashcam_enabled_at_ms";
    static final String DASHCAM_REMINDER_SHOWN = "dashcam_reminder_shown";
    static final String TRUCK_PREV_MEDIA = "truck_prev_media";
    static final String TRUCK_PREV_NOTIFICATION = "truck_prev_notification";
    static final String TRUCK_PREV_TIMEOUT_MS = "truck_prev_timeout_ms";
    static final String WORK_ACTIVE = "work_active";
    static final String WORK_PREV_NOTIFICATION = "work_prev_notification";
    static final String WORK_PREV_RING = "work_prev_ring";
    static final String VPN_PRIVATE_DNS_ACTIVE = "vpn_private_dns_active";
    static final String VPN_PRIVATE_DNS_MANAGED = "vpn_private_dns_managed";

    private static final String PREFS = "vox_automation";
    private static final int MAX_LOG_LENGTH = 60000;

    private AutomationPrefs() {
    }

    static SharedPreferences get(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context, String key) {
        return get(context).getBoolean(key, true);
    }

    static boolean enabled(Context context, String key, boolean defaultValue) {
        return get(context).getBoolean(key, defaultValue);
    }

    static void log(Context context, String message) {
        String safe = message == null ? "" : message;
        if (safe.length() > 1200) {
            safe = safe.substring(0, 1200);
        }
        String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
        String line = timestamp + "  " + safe;
        SharedPreferences prefs = get(context);
        String history = prefs.getString(LOG_HISTORY, "");
        String updatedHistory = history.length() == 0 ? line : history + "\n\n" + line;
        if (updatedHistory.length() > MAX_LOG_LENGTH) {
            updatedHistory = updatedHistory.substring(updatedHistory.length() - MAX_LOG_LENGTH);
            int firstBreak = updatedHistory.indexOf("\n\n");
            if (firstBreak >= 0 && firstBreak + 2 < updatedHistory.length()) {
                updatedHistory = updatedHistory.substring(firstBreak + 2);
            }
        }
        prefs.edit()
                .putString(LAST_LOG, line)
                .putString(LOG_HISTORY, updatedHistory)
                .apply();
    }

    static String logs(Context context) {
        return get(context).getString(LOG_HISTORY, "");
    }

    static void clearLogs(Context context) {
        get(context).edit()
                .remove(LAST_LOG)
                .remove(LOG_HISTORY)
                .apply();
    }

    static String insideKey(String placeId) {
        return "place_inside_" + placeId;
    }
}
