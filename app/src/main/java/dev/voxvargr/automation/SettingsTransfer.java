package dev.voxvargr.automation;

import android.app.PendingIntent;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

/** Creates and imports portable Vox Automation transfer artifacts. */
final class SettingsTransfer {
    static final String MIME_APK = "application/vnd.android.package-archive";
    static final String MIME_SETTINGS = "application/vnd.voxvargr.automation.settings+json";
    static final String APK_SUFFIX = ".apk";
    static final String SETTINGS_SUFFIX = ".voxsettings.json";
    static final String TRANSFER_DIRECTORY = "transfer";

    private static final String FORMAT = "dev.voxvargr.automation.settings";
    private static final int SCHEMA_VERSION = 6;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MAX_BACKUP_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PLACES = 100;
    private static final int MAX_NOTIFICATION_PACKAGES = 500;
    private static final long OLD_EXPORT_AGE_MS = 7L * 24L * 60L * 60L * 1000L;

    private static final String ENABLED_DEVICE_WORK_PHONE =
            AutomationPrefs.ENABLED_DEVICE_WORK_PHONE;
    private static final String WORK_FORWARD_DESTINATION =
            AutomationPrefs.WORK_FORWARD_DESTINATION;
    private static final String WORK_FORWARD_MISSED_CALLS =
            AutomationPrefs.WORK_FORWARD_MISSED_CALLS;
    private static final String WORK_FORWARD_SMS = AutomationPrefs.WORK_FORWARD_SMS;
    private static final String WORK_FORWARD_GOOGLE_MESSAGES_RCS =
            AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS;
    private static final String WORK_FORWARD_NOTIFICATIONS =
            AutomationPrefs.WORK_FORWARD_NOTIFICATIONS;
    private static final String WORK_FORWARD_BATTERY = AutomationPrefs.WORK_FORWARD_BATTERY;
    private static final String WORK_FORWARD_BATTERY_THRESHOLD =
            AutomationPrefs.WORK_FORWARD_BATTERY_THRESHOLD;
    private static final String WORK_FORWARD_RULE_ENABLED =
            AutomationPrefs.WORK_FORWARD_RULE_ENABLED;
    private static final String WORK_FORWARD_RULE_START_MINUTE =
            AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE;
    private static final String WORK_FORWARD_RULE_END_MINUTE =
            AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE;
    private static final String WORK_FORWARD_RULE_DAY_MODE =
            AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE;
    private static final String WORK_FORWARD_RULE_LOCATION_MODE =
            AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE;
    private static final String WORK_FORWARD_NOTIFICATION_PACKAGES =
            AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES;

    private static final BooleanPreference[] BOOLEAN_PREFERENCES = {
            new BooleanPreference(AutomationPrefs.ENABLED_CONTEXT, true),
            new BooleanPreference(AutomationPrefs.ENABLED_PLACE_VIBRATE, false),
            new BooleanPreference(AutomationPrefs.ENABLED_TRUCK, true),
            new BooleanPreference(AutomationPrefs.ENABLED_BOOT_REPAIR, true),
            new BooleanPreference(AutomationPrefs.ENABLED_ANEKO, false),
            new BooleanPreference(AutomationPrefs.ENABLED_COOLING, true),
            new BooleanPreference(AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true),
            new BooleanPreference(AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true),
            new BooleanPreference(AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false),
            new BooleanPreference(
                    AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS,
                    true
            ),
            new BooleanPreference(AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false),
            new BooleanPreference(WORK_FORWARD_MISSED_CALLS, true),
            new BooleanPreference(WORK_FORWARD_SMS, true),
            new BooleanPreference(WORK_FORWARD_GOOGLE_MESSAGES_RCS, false),
            new BooleanPreference(WORK_FORWARD_NOTIFICATIONS, false),
            new BooleanPreference(WORK_FORWARD_BATTERY, true),
            new BooleanPreference(WORK_FORWARD_RULE_ENABLED, false)
    };

    private static final IntegerPreference[] INTEGER_PREFERENCES = {
            new IntegerPreference(WORK_FORWARD_BATTERY_THRESHOLD,
                    WorkPhonePolicy.DEFAULT_BATTERY_THRESHOLD, 1, 100),
            new IntegerPreference(WORK_FORWARD_RULE_START_MINUTE,
                    WorkPhonePolicy.DEFAULT_RULE_START_MINUTE, 0, 1439),
            new IntegerPreference(WORK_FORWARD_RULE_END_MINUTE,
                    WorkPhonePolicy.DEFAULT_RULE_END_MINUTE, 0, 1439)
    };

    private static final StringPreference[] STRING_PREFERENCES = {
            new StringPreference(WORK_FORWARD_DESTINATION, "", 128),
            new StringPreference(WORK_FORWARD_RULE_DAY_MODE,
                    WorkPhonePolicy.DEFAULT_RULE_DAY_MODE, 64),
            new StringPreference(WORK_FORWARD_RULE_LOCATION_MODE,
                    WorkPhonePolicy.DEFAULT_RULE_LOCATION_MODE, 64)
    };

    private SettingsTransfer() {
    }

    /**
     * Copies the currently installed, signed APK without modification and creates a portable
     * settings sidecar. File I/O is synchronous; callers should invoke this off the UI thread.
     */
    static ExportResult createExport(Context context) {
        if (context == null) {
            return ExportResult.failure("App context is unavailable");
        }
        Context appContext = context.getApplicationContext();
        File apkFile = null;
        File settingsFile = null;
        try {
            ApplicationInfo applicationInfo = appContext.getApplicationInfo();
            if (applicationInfo.sourceDir == null || applicationInfo.sourceDir.length() == 0) {
                throw new IOException("Installed APK path is unavailable");
            }
            if (applicationInfo.splitSourceDirs != null
                    && applicationInfo.splitSourceDirs.length > 0) {
                throw new IOException("This split-APK build cannot be shared as one installable APK");
            }
            File sourceApk = new File(applicationInfo.sourceDir);
            if (!sourceApk.isFile() || !sourceApk.canRead()) {
                throw new IOException("Installed APK cannot be read");
            }

            PackageInfo packageInfo = appContext.getPackageManager()
                    .getPackageInfo(appContext.getPackageName(), 0);
            String versionName = packageInfo.versionName == null
                    ? "unknown" : packageInfo.versionName;
            long versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? packageInfo.getLongVersionCode() : packageInfo.versionCode;

            File transferDirectory = new File(appContext.getCacheDir(), TRANSFER_DIRECTORY);
            ensureTransferDirectory(transferDirectory);
            pruneOldExports(transferDirectory, System.currentTimeMillis());

            long now = System.currentTimeMillis();
            String timestamp = fileTimestamp(now);
            String stem = "VoxAutomation-" + safeFilePart(versionName)
                    + "-v" + versionCode + "-" + timestamp + "-" + now;
            apkFile = new File(transferDirectory, stem + APK_SUFFIX);
            settingsFile = new File(transferDirectory, stem + SETTINGS_SUFFIX);

            String apkSha256 = copyApkAndHash(sourceApk, apkFile);
            JSONObject backup = createBackupJson(
                    appContext,
                    packageInfo,
                    versionCode,
                    apkSha256,
                    now
            );
            writeUtf8Atomically(settingsFile, backup.toString(2) + "\n");

            Uri apkUri = transferUri(appContext, apkFile);
            Uri settingsUri = transferUri(appContext, settingsFile);
            ArrayList<Uri> streams = new ArrayList<>(2);
            streams.add(apkUri);
            streams.add(settingsUri);

            ClipData clipData = ClipData.newRawUri("Vox Automation APK", apkUri);
            clipData.addItem(new ClipData.Item(settingsUri));
            Intent shareIntent = new Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams)
                    .putExtra(Intent.EXTRA_MIME_TYPES,
                            new String[]{MIME_APK, MIME_SETTINGS})
                    .putExtra(Intent.EXTRA_SUBJECT, "Vox Automation app and settings")
                    .putExtra(Intent.EXTRA_TEXT,
                            "Install the APK, then import the .voxsettings.json file in Vox "
                                    + "Automation. The settings file contains private saved "
                                    + "places and forwarding configuration.")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            shareIntent.setClipData(clipData);
            return ExportResult.success(apkFile, settingsFile, shareIntent);
        } catch (PackageManager.NameNotFoundException | IOException
                 | GeneralSecurityException | JSONException | RuntimeException e) {
            deleteQuietly(apkFile);
            deleteQuietly(settingsFile);
            return ExportResult.failure("Transfer could not be created: " + safeMessage(e));
        }
    }

    /**
     * Imports only whitelisted portable configuration from a settings URI. The import replaces
     * the saved place list, clears all derived inside/outside flags, and deliberately leaves both
     * device master switches off. File I/O is synchronous.
     */
    static ImportResult importSettings(Context context, Uri uri) {
        if (context == null || uri == null) {
            return ImportResult.failure("Choose a Vox Automation settings file");
        }
        Context appContext = context.getApplicationContext();
        try {
            String raw = readUtf8Limited(appContext, uri);
            ValidatedBackup backup = validateBackup(new JSONObject(raw));
            Forwarding.get(appContext).archiveBeforeImport();
            SharedPreferences preferences = AutomationPrefs.get(appContext);
            List<Place> previousPlaces = PlaceStore.load(appContext);

            JSONArray placesJson = new JSONArray();
            for (Place place : backup.places) {
                placesJson.put(place.toJson());
            }

            SharedPreferences.Editor editor = preferences.edit();
            for (Map.Entry<String, Boolean> entry : backup.booleans.entrySet()) {
                editor.putBoolean(entry.getKey(), entry.getValue());
            }
            for (Map.Entry<String, Integer> entry : backup.integers.entrySet()) {
                editor.putInt(entry.getKey(), entry.getValue());
            }
            for (Map.Entry<String, String> entry : backup.strings.entrySet()) {
                editor.putString(entry.getKey(), entry.getValue());
            }
            editor.putStringSet(WORK_FORWARD_NOTIFICATION_PACKAGES,
                    new LinkedHashSet<>(backup.notificationPackages));
            editor.putString(AutomationPrefs.PLACES_JSON, placesJson.toString());

            for (String key : preferences.getAll().keySet()) {
                if (key.startsWith("place_inside_")) {
                    editor.remove(key);
                }
            }
            editor.remove(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN);
            editor.remove(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS);
            editor.remove(AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT);
            editor.remove(AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_MS);
            editor.remove(AutomationPrefs.WORK_FORWARD_RECENT_EVENT_HASHES);
            editor.remove(AutomationPrefs.WORK_FORWARD_RECENT_CARRIER_SMS_BODY_HASHES);
            editor.remove(AutomationPrefs.WORK_FORWARD_CARRIER_SMS_HASH_SALT);
            editor.remove(AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES);
            editor.remove(AutomationPrefs.WORK_FORWARD_LAST_STATUS);
            editor.putBoolean(AutomationPrefs.ENABLED_DEVICE_REDMAGIC, false);
            editor.putBoolean(ENABLED_DEVICE_WORK_PHONE, false);
            editor.putBoolean(Forwarding.ENABLED, false);
            editor.putBoolean("vox_taildrop_receive", false);
            editor.putString(PixelLightStore.CONFIG, backup.pixelLights.toString());
            editor.putBoolean(PixelLightStore.BRIGHTNESS_90_MIGRATED, true);
            JSONObject forwarding = backup.forwarding;
            if (forwarding != null) {
                editor.putStringSet(Forwarding.PACKAGES,
                        validateNotificationPackages(forwarding.getJSONArray("packages")));
                editor.putInt(Forwarding.ALLOW_START, forwarding.getInt("start"));
                editor.putInt(Forwarding.ALLOW_END, forwarding.getInt("end"));
                Set<String> scheduleDays = new HashSet<>();
                JSONArray days = forwarding.getJSONArray("days");
                for (int index = 0; index < days.length(); index++) scheduleDays.add(days.getString(index));
                editor.putStringSet(Forwarding.DAYS, scheduleDays);
                editor.putBoolean(Forwarding.RULE_ENABLED, forwarding.getBoolean("enabled"));
                editor.putBoolean(Forwarding.FINISH_OUTSIDE, forwarding.getBoolean("finishOutside"));
                editor.putString(Forwarding.APP_RULES, forwarding.getJSONObject("appRules").toString());
                editor.putString("vox_forward_include", forwarding.getString("include"));
                editor.putString("vox_forward_exclude", forwarding.getString("exclude"));
                editor.putString(Forwarding.ZONE, forwarding.getString("timezone"));
            } else {
                editor.putStringSet(Forwarding.PACKAGES, new HashSet<>(backup.notificationPackages));
                editor.putBoolean(Forwarding.RULE_ENABLED, false);
                editor.putInt(Forwarding.ALLOW_START, -1).putInt(Forwarding.ALLOW_END, -1);
                editor.putStringSet(Forwarding.DAYS, Collections.emptySet());
                editor.putString(Forwarding.APP_RULES, "{}");
            }
            if (!WorkPhoneForwarder.commitSettingsImport(editor)) {
                return ImportResult.failure("Settings could not be saved");
            }

            unregisterOldPlaceAlerts(appContext, previousPlaces);
            Forwarding.get(appContext).onSettingsChanged("settings imported");
            PixelLightRuntime.reconcile(appContext);
            return ImportResult.success(backup.places.size());
        } catch (Exception e) {
            return ImportResult.failure("Settings could not be imported: " + safeMessage(e));
        }
    }

    static String providerAuthority(Context context) {
        return context.getPackageName() + ".transfer";
    }

    // Flash-a-holic uses the same whitelist/schema without copying an extra APK or exporting keys.
    static File createPortableBackup(Context context, File destination) throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        JSONObject backup = createBackupJson(context, info, info.getLongVersionCode(),
                FlashArchive.hash(new File(info.applicationInfo.sourceDir)), System.currentTimeMillis());
        writeUtf8Atomically(destination, backup.toString(2));
        return destination;
    }

    private static JSONObject createBackupJson(Context context, PackageInfo packageInfo,
                                               long versionCode, String apkSha256,
                                               long createdAtMs) throws JSONException {
        SharedPreferences preferences = AutomationPrefs.get(context);
        JSONObject portable = new JSONObject();
        for (BooleanPreference preference : BOOLEAN_PREFERENCES) {
            portable.put(preference.key,
                    readBoolean(preferences, preference.key, preference.defaultValue));
        }
        for (IntegerPreference preference : INTEGER_PREFERENCES) {
            portable.put(preference.key,
                    clamp(readInteger(preferences, preference.key, preference.defaultValue),
                            preference.minimum, preference.maximum));
        }
        for (StringPreference preference : STRING_PREFERENCES) {
            String value = readString(preferences, preference.key, preference.defaultValue);
            portable.put(preference.key, boundedString(value, preference.maximumLength));
        }

        ArrayList<String> notificationPackages = new ArrayList<>(
                readStringSet(preferences, WORK_FORWARD_NOTIFICATION_PACKAGES));
        Collections.sort(notificationPackages);
        JSONArray packageArray = new JSONArray();
        for (String packageName : notificationPackages) {
            if (validPackageName(packageName)) {
                packageArray.put(packageName);
            }
        }
        portable.put(WORK_FORWARD_NOTIFICATION_PACKAGES, packageArray);

        JSONArray places = new JSONArray();
        for (Place place : PlaceStore.load(context)) {
            places.put(place.toJson());
        }

        JSONObject source = new JSONObject();
        source.put("packageName", context.getPackageName());
        source.put("versionName", packageInfo.versionName == null ? "" : packageInfo.versionName);
        source.put("versionCode", versionCode);
        source.put("apkSha256", apkSha256);

        JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("createdAtEpochMs", createdAtMs);
        root.put("source", source);
        root.put("preferences", portable);
        root.put("places", places);
        JSONObject forwarding = new JSONObject()
                .put("packages", new JSONArray(new ArrayList<>(preferences.getStringSet(
                        Forwarding.PACKAGES, Collections.emptySet()))))
                .put("start", preferences.getInt(Forwarding.ALLOW_START, -1))
                .put("end", preferences.getInt(Forwarding.ALLOW_END, -1))
                .put("days", new JSONArray(new ArrayList<>(preferences.getStringSet(
                        Forwarding.DAYS, Collections.emptySet()))))
                .put("enabled", preferences.getBoolean(Forwarding.RULE_ENABLED, false))
                .put("finishOutside", preferences.getBoolean(Forwarding.FINISH_OUTSIDE, false))
                .put("include", preferences.getString("vox_forward_include", ""))
                .put("exclude", preferences.getString("vox_forward_exclude", ""))
                .put("timezone", preferences.getString(Forwarding.ZONE, ""))
                .put("appRules", new JSONObject(preferences.getString(Forwarding.APP_RULES, "{}")));
        root.put("notificationForwarding", forwarding);
        root.put("pixelLights", PixelLightStore.portable(context));
        return root;
    }

    private static ValidatedBackup validateBackup(JSONObject root) throws JSONException {
        if (!FORMAT.equals(requiredString(root, "format", 100))) {
            throw new IllegalArgumentException("This is not a Vox Automation settings file");
        }
        int schemaVersion = requiredInteger(root, "schemaVersion", 1, Integer.MAX_VALUE);
        if (schemaVersion > SCHEMA_VERSION) {
            throw new IllegalArgumentException("Settings were created by a newer app version");
        }
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("Settings format is no longer supported");
        }

        JSONObject portable = requiredObject(root, "preferences");
        LinkedHashMap<String, Boolean> booleans = new LinkedHashMap<>();
        for (BooleanPreference preference : BOOLEAN_PREFERENCES) {
            if (schemaVersion < 6 && AutomationPrefs.ENABLED_PLACE_VIBRATE.equals(preference.key)) {
                booleans.put(preference.key, false);
            } else if (schemaVersion == 1 && WORK_FORWARD_GOOGLE_MESSAGES_RCS.equals(preference.key)) {
                booleans.put(preference.key, false);
            } else if (schemaVersion < 3
                    && AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS
                    .equals(preference.key)) {
                booleans.put(preference.key, true);
            } else {
                booleans.put(preference.key, requiredBoolean(portable, preference.key));
            }
        }
        LinkedHashMap<String, Integer> integers = new LinkedHashMap<>();
        for (IntegerPreference preference : INTEGER_PREFERENCES) {
            integers.put(preference.key, requiredInteger(portable, preference.key,
                    preference.minimum, preference.maximum));
        }
        LinkedHashMap<String, String> strings = new LinkedHashMap<>();
        for (StringPreference preference : STRING_PREFERENCES) {
            String value = requiredString(portable, preference.key, preference.maximumLength);
            ensureNoControlCharacters(preference.key, value);
            strings.put(preference.key, value);
        }
        String dayMode = strings.get(WORK_FORWARD_RULE_DAY_MODE);
        if (!WorkPhonePolicy.DAY_EVERY.equals(dayMode)
                && !WorkPhonePolicy.DAY_WEEKDAYS.equals(dayMode)
                && !WorkPhonePolicy.DAY_WEEKENDS.equals(dayMode)) {
            throw new IllegalArgumentException("Invalid forwarding day mode");
        }
        String locationMode = strings.get(WORK_FORWARD_RULE_LOCATION_MODE);
        if (!WorkPhonePolicy.LOCATION_ANYWHERE.equals(locationMode)
                && !WorkPhonePolicy.LOCATION_WORK.equals(locationMode)) {
            throw new IllegalArgumentException("Invalid forwarding location mode");
        }

        Set<String> notificationPackages = validateNotificationPackages(
                requiredArray(portable, WORK_FORWARD_NOTIFICATION_PACKAGES));
        List<Place> places = validatePlaces(requiredArray(root, "places"));
        JSONObject forwarding = schemaVersion >= 4 ? requiredObject(root, "notificationForwarding") : null;
        if (forwarding != null) {
            validateNotificationPackages(requiredArray(forwarding, "packages"));
            requiredInteger(forwarding, "start", -1, 1439);
            requiredInteger(forwarding, "end", -1, 1439);
            requiredBoolean(forwarding, "enabled");
            requiredBoolean(forwarding, "finishOutside");
            requiredString(forwarding, "include", 256);
            requiredString(forwarding, "exclude", 256);
            requiredString(forwarding, "timezone", 100);
            validateScheduleDays(requiredArray(forwarding, "days"));
            JSONObject appRules = requiredObject(forwarding, "appRules");
            if (appRules.length() > MAX_NOTIFICATION_PACKAGES) throw new IllegalArgumentException("Too many app rules");
            java.util.Iterator<String> keys = appRules.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!validPackageName(key)) throw new IllegalArgumentException("Invalid rule app");
                JSONObject rule = requiredObject(appRules, key);
                requiredInteger(rule, "start", 0, 1439);
                requiredInteger(rule, "end", 0, 1439);
                requiredBoolean(rule, "enabled");
                requiredBoolean(rule, "finishOutside");
                requiredString(rule, "include", 256);
                requiredString(rule, "exclude", 256);
                validateScheduleDays(requiredArray(rule, "days"));
            }
        }
        JSONObject pixelLights = schemaVersion >= 5 ? requiredObject(root, "pixelLights") : PixelLightConfig.defaults();
        String lightError = PixelLightConfig.validate(pixelLights);
        if (!lightError.isEmpty()) throw new IllegalArgumentException(lightError);
        pixelLights = PixelLightConfig.normalize(pixelLights);
        pixelLights.put("enabled", false).put("pauseUntil", 0L);
        return new ValidatedBackup(booleans, integers, strings,
                notificationPackages, places, forwarding, pixelLights);
    }

    private static void validateScheduleDays(JSONArray days) throws JSONException {
        if (days.length() > 7) throw new IllegalArgumentException("Too many weekdays");
        for (int index = 0; index < days.length(); index++) {
            String day = days.getString(index);
            if (!day.matches("[1-7]")) throw new IllegalArgumentException("Invalid weekday");
        }
    }

    private static Set<String> validateNotificationPackages(JSONArray array) throws JSONException {
        if (array.length() > MAX_NOTIFICATION_PACKAGES) {
            throw new IllegalArgumentException("Too many notification apps");
        }
        LinkedHashSet<String> packages = new LinkedHashSet<>();
        for (int i = 0; i < array.length(); i++) {
            Object raw = array.get(i);
            if (!(raw instanceof String) || !validPackageName((String) raw)) {
                throw new IllegalArgumentException("Invalid notification app entry");
            }
            packages.add((String) raw);
        }
        return packages;
    }

    private static List<Place> validatePlaces(JSONArray array) throws JSONException {
        if (array.length() > MAX_PLACES) {
            throw new IllegalArgumentException("Too many saved places");
        }
        ArrayList<Place> places = new ArrayList<>(array.length());
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            Object rawPlace = array.get(i);
            if (!(rawPlace instanceof JSONObject)) {
                throw new IllegalArgumentException("Invalid saved place entry");
            }
            JSONObject object = (JSONObject) rawPlace;
            String id = requiredString(object, "id", 128);
            try {
                if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Saved place has an invalid ID");
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("Saved place IDs are duplicated");
            }
            String kind = requiredString(object, "kind", 16);
            if (!Place.KIND_HOME.equals(kind) && !Place.KIND_WORK.equals(kind)
                    && !Place.KIND_QUIET.equals(kind)) {
                throw new IllegalArgumentException("Saved place has an invalid kind");
            }
            String name = requiredString(object, "name", 100);
            if (name.length() == 0) {
                throw new IllegalArgumentException("Saved place name is empty");
            }
            ensureNoControlCharacters("place name", name);
            double latitude = requiredDouble(object, "latitude", -90.0, 90.0);
            double longitude = requiredDouble(object, "longitude", -180.0, 180.0);
            double radius = requiredDouble(object, "radiusMeters", 50.0, 3000.0);
            boolean enabled = requiredBoolean(object, "enabled");
            String wifiSsid = requiredString(object, "wifiSsid", 256);
            String wifiBssid = requiredString(object, "wifiBssid", 64);
            ensureNoControlCharacters("Wi-Fi SSID", wifiSsid);
            ensureNoControlCharacters("Wi-Fi BSSID", wifiBssid);
            boolean vibrate = object.has("vibrate") ? requiredBoolean(object, "vibrate")
                    : Place.KIND_QUIET.equals(kind);
            places.add(new Place(id, kind, name, latitude, longitude,
                    (float) radius, enabled, wifiSsid, wifiBssid, vibrate));
        }
        return places;
    }

    private static JSONObject requiredObject(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof JSONObject)) {
            throw new IllegalArgumentException(key + " must be an object");
        }
        return (JSONObject) value;
    }

    private static JSONArray requiredArray(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof JSONArray)) {
            throw new IllegalArgumentException(key + " must be a list");
        }
        return (JSONArray) value;
    }

    private static boolean requiredBoolean(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException(key + " must be true or false");
        }
        return (Boolean) value;
    }

    private static int requiredInteger(JSONObject object, String key, int minimum, int maximum)
            throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
        double number = ((Number) value).doubleValue();
        if (Double.isNaN(number) || Double.isInfinite(number) || number != Math.rint(number)
                || number < minimum || number > maximum) {
            throw new IllegalArgumentException(key + " is outside its allowed range");
        }
        return (int) number;
    }

    private static double requiredDouble(JSONObject object, String key,
                                         double minimum, double maximum) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        double number = ((Number) value).doubleValue();
        if (Double.isNaN(number) || Double.isInfinite(number)
                || number < minimum || number > maximum) {
            throw new IllegalArgumentException(key + " is outside its allowed range");
        }
        return number;
    }

    private static String requiredString(JSONObject object, String key, int maximumLength)
            throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(key + " must be text");
        }
        String text = (String) value;
        if (text.length() > maximumLength) {
            throw new IllegalArgumentException(key + " is too long");
        }
        return text;
    }

    private static String readUtf8Limited(Context context, Uri uri) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Selected settings file cannot be opened");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BACKUP_BYTES) {
                    throw new IOException("Settings file is too large");
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String copyApkAndHash(File source, File destination)
            throws IOException, GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        File temporary = new File(destination.getParentFile(), destination.getName() + ".tmp");
        deleteQuietly(temporary);
        try (InputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                digest.update(buffer, 0, read);
            }
            output.flush();
            output.getFD().sync();
        } catch (IOException e) {
            deleteQuietly(temporary);
            throw e;
        }
        if (!temporary.renameTo(destination)) {
            deleteQuietly(temporary);
            throw new IOException("APK transfer copy could not be finalized");
        }
        if (destination.length() != source.length()) {
            deleteQuietly(destination);
            throw new IOException("APK transfer copy is incomplete");
        }
        return toHex(digest.digest());
    }

    private static void writeUtf8Atomically(File destination, String value) throws IOException {
        File temporary = new File(destination.getParentFile(), destination.getName() + ".tmp");
        deleteQuietly(temporary);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        } catch (IOException e) {
            deleteQuietly(temporary);
            throw e;
        }
        if (!temporary.renameTo(destination)) {
            deleteQuietly(temporary);
            throw new IOException("Settings transfer file could not be finalized");
        }
    }

    private static void ensureTransferDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Transfer cache directory could not be created");
        }
        File canonicalCache = directory.getParentFile().getCanonicalFile();
        File canonicalDirectory = directory.getCanonicalFile();
        if (!TRANSFER_DIRECTORY.equals(canonicalDirectory.getName())
                || !canonicalCache.equals(canonicalDirectory.getParentFile())) {
            throw new IOException("Transfer cache directory is invalid");
        }
    }

    private static void pruneOldExports(File directory, long now) {
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            boolean transferArtifact = name.endsWith(APK_SUFFIX)
                    || name.endsWith(SETTINGS_SUFFIX) || name.endsWith(".tmp");
            if (file.isFile() && transferArtifact
                    && now - file.lastModified() > OLD_EXPORT_AGE_MS) {
                deleteQuietly(file);
            }
        }
    }

    private static Uri transferUri(Context context, File file) throws IOException {
        File root = new File(context.getCacheDir(), TRANSFER_DIRECTORY).getCanonicalFile();
        File canonical = file.getCanonicalFile();
        if (!root.equals(canonical.getParentFile())) {
            throw new IOException("Transfer artifact is outside the transfer cache");
        }
        return new Uri.Builder()
                .scheme("content")
                .authority(providerAuthority(context))
                .appendPath(canonical.getName())
                .build();
    }

    private static void unregisterOldPlaceAlerts(Context context, List<Place> places) {
        LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            return;
        }
        for (Place place : places) {
            Intent intent = new Intent(context, AutomationReceiver.class)
                    .setAction(AutomationEngine.ACTION_GEOFENCE)
                    .setData(Uri.parse("voxautomation://geofence/" + place.id))
                    .putExtra("place_id", place.id)
                    .putExtra("place_kind", place.kind);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pendingIntent = PendingIntent.getBroadcast(
                    context, place.id.hashCode(), intent, flags);
            try {
                manager.removeProximityAlert(pendingIntent);
            } catch (SecurityException ignored) {
            }
            pendingIntent.cancel();
        }
    }

    private static boolean readBoolean(SharedPreferences preferences, String key,
                                       boolean defaultValue) {
        Object value = preferences.getAll().get(key);
        return value instanceof Boolean ? (Boolean) value : defaultValue;
    }

    private static int readInteger(SharedPreferences preferences, String key, int defaultValue) {
        Object value = preferences.getAll().get(key);
        return value instanceof Number ? ((Number) value).intValue() : defaultValue;
    }

    private static String readString(SharedPreferences preferences, String key,
                                     String defaultValue) {
        Object value = preferences.getAll().get(key);
        return value instanceof String ? (String) value : defaultValue;
    }

    private static Set<String> readStringSet(SharedPreferences preferences, String key) {
        Object value = preferences.getAll().get(key);
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        if (value instanceof Set<?>) {
            for (Object entry : (Set<?>) value) {
                if (entry instanceof String) {
                    copy.add((String) entry);
                }
            }
        }
        return copy;
    }

    private static boolean validPackageName(String packageName) {
        if (packageName == null || packageName.length() == 0 || packageName.length() > 255
                || packageName.startsWith(".") || packageName.endsWith(".")
                || packageName.contains("..")) {
            return false;
        }
        for (int i = 0; i < packageName.length(); i++) {
            char character = packageName.charAt(i);
            if (!(character == '.' || character == '_'
                    || character >= 'a' && character <= 'z'
                    || character >= 'A' && character <= 'Z'
                    || character >= '0' && character <= '9')) {
                return false;
            }
        }
        return true;
    }

    private static void ensureNoControlCharacters(String label, String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException(label + " contains unsupported characters");
            }
        }
    }

    private static String boundedString(String value, int maximumLength) {
        String safe = value == null ? "" : value;
        return safe.length() <= maximumLength ? safe : safe.substring(0, maximumLength);
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String safeFilePart(String value) {
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < value.length() && safe.length() < 40; i++) {
            char character = value.charAt(i);
            if (Character.isLetterOrDigit(character) || character == '.'
                    || character == '-' || character == '_') {
                safe.append(character);
            } else {
                safe.append('_');
            }
        }
        return safe.length() == 0 ? "unknown" : safe.toString();
    }

    private static String fileTimestamp(long timeMs) {
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(timeMs));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return hex.toString();
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().length() == 0
                ? exception.getClass().getSimpleName() : message.trim();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    static final class ExportResult {
        final boolean success;
        final String message;
        final Intent shareIntent;
        final File apkFile;
        final File settingsFile;

        private ExportResult(boolean success, String message, Intent shareIntent,
                             File apkFile, File settingsFile) {
            this.success = success;
            this.message = message;
            this.shareIntent = shareIntent;
            this.apkFile = apkFile;
            this.settingsFile = settingsFile;
        }

        private static ExportResult success(File apkFile, File settingsFile,
                                            Intent shareIntent) {
            return new ExportResult(true,
                    "App and portable settings are ready to share",
                    shareIntent, apkFile, settingsFile);
        }

        private static ExportResult failure(String message) {
            return new ExportResult(false, message, null, null, null);
        }
    }

    static final class ImportResult {
        final boolean success;
        final String message;
        final int placeCount;

        private ImportResult(boolean success, String message, int placeCount) {
            this.success = success;
            this.message = message;
            this.placeCount = placeCount;
        }

        private static ImportResult success(int placeCount) {
            return new ImportResult(true,
                    "Imported " + placeCount + " saved place"
                            + (placeCount == 1 ? "" : "s")
                            + ". Device modes remain off until enabled here.",
                    placeCount);
        }

        private static ImportResult failure(String message) {
            return new ImportResult(false, message, 0);
        }
    }

    private static final class ValidatedBackup {
        final Map<String, Boolean> booleans;
        final Map<String, Integer> integers;
        final Map<String, String> strings;
        final Set<String> notificationPackages;
        final List<Place> places;
        final JSONObject forwarding;
        final JSONObject pixelLights;

        ValidatedBackup(Map<String, Boolean> booleans, Map<String, Integer> integers,
                        Map<String, String> strings, Set<String> notificationPackages,
                        List<Place> places, JSONObject forwarding, JSONObject pixelLights) {
            this.booleans = booleans;
            this.integers = integers;
            this.strings = strings;
            this.notificationPackages = notificationPackages;
            this.places = places;
            this.forwarding = forwarding;
            this.pixelLights = pixelLights;
        }
    }

    private static final class BooleanPreference {
        final String key;
        final boolean defaultValue;

        BooleanPreference(String key, boolean defaultValue) {
            this.key = key;
            this.defaultValue = defaultValue;
        }
    }

    private static final class IntegerPreference {
        final String key;
        final int defaultValue;
        final int minimum;
        final int maximum;

        IntegerPreference(String key, int defaultValue, int minimum, int maximum) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.minimum = minimum;
            this.maximum = maximum;
        }
    }

    private static final class StringPreference {
        final String key;
        final String defaultValue;
        final int maximumLength;

        StringPreference(String key, String defaultValue, int maximumLength) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.maximumLength = maximumLength;
        }
    }
}
