package dev.voxvargr.automation;

import android.app.NotificationManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Isolated preferences and emulator-only Android sound integration; never target a personal phone. */
@RunWith(AndroidJUnit4.class)
public final class PlaceSoundIntegrationTest {
    private Context context;
    private SharedPreferences prefs;
    private AudioManager audio;
    private int previousRinger;
    private int previousAlarm;
    private boolean previousAlarmMuted;
    private int previousMedia;
    private int previousRing;
    private int previousNotification;
    private boolean changedRingVolumes;
    private boolean previousPolicyAccess;

    @Before public void setup() throws Exception {
        assumeTrue("Emulator-only sound fixture", Build.HARDWARE.contains("ranchu")
                || Build.HARDWARE.contains("goldfish"));
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences("place_sound_integration_fixture", mode);
            }
        };
        prefs = AutomationPrefs.get(context);
        assertTrue(prefs.edit().clear().putBoolean(AutomationPrefs.ENABLED_CONTEXT, false)
                .putBoolean(AutomationPrefs.ENABLED_TRUCK, false)
                .putBoolean(AutomationPrefs.ENABLED_PLACE_VIBRATE, true)
                .putBoolean(Forwarding.ENABLED, false).commit());
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        previousRinger = audio.getRingerMode();
        previousAlarm = audio.getStreamVolume(AudioManager.STREAM_ALARM);
        previousAlarmMuted = audio.isStreamMute(AudioManager.STREAM_ALARM);
        previousMedia = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        previousRing = audio.getStreamVolume(AudioManager.STREAM_RING);
        previousNotification = audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
        NotificationManager notifications = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        previousPolicyAccess = notifications.isNotificationPolicyAccessGranted();
        if (!previousPolicyAccess) shell("cmd notification allow_dnd " + context.getPackageName());
    }

    @After public void cleanup() throws Exception {
        if (audio != null) {
            try {
                if (changedRingVolumes) {
                    audio.setStreamVolume(AudioManager.STREAM_RING, previousRing,
                            AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
                    audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, previousNotification,
                            AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
                }
                audio.setRingerMode(previousRinger);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, previousMedia,
                        AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
            } finally {
                if (!previousPolicyAccess) shell("cmd notification disallow_dnd " + context.getPackageName());
            }
        }
        if (prefs != null) assertTrue(prefs.edit().clear().commit());
    }

    @Test public void overlappingPlacesRestoreOnlyAfterLastExitAndLeaveMediaAlone() {
        int alarm = setAudibleBaseline();
        int media = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        Place home = place(Place.KIND_HOME, 40.0, true, "", "");
        Place quiet = place(Place.KIND_QUIET, 40.0001, true, "", "");
        PlaceStore.save(context, Arrays.asList(home, quiet));
        assertTrue("Independent of old Home/night/work profiles", new AutomationEngine().placeTrackingNeeded(context));
        inside(home, true); inside(quiet, true);
        new AutomationEngine().applyContextProfiles(context, "fixture entry");
        assertQuiet(media);
        inside(home, false);
        new AutomationEngine().applyContextProfiles(context, "first overlap exit");
        assertQuiet(media);
        inside(quiet, false);
        new AutomationEngine().applyContextProfiles(context, "last overlap exit");
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals(alarm, audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        assertFalse(PlaceSoundController.ownsSound(context));
    }

    @Test public void disablingMasterOrDeletingLastPlaceReleasesSoundSnapshot() {
        int alarm = setAudibleBaseline();
        int media = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(quiet)); inside(quiet, true);
        assertTrue(PlaceSoundController.reconcile(context)); assertQuiet(media);
        assertTrue(prefs.edit().putBoolean(AutomationPrefs.ENABLED_PLACE_VIBRATE, false).commit());
        new AutomationEngine().applyContextProfiles(context, "master disabled");
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals(alarm, audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertFalse(new AutomationEngine().placeTrackingNeeded(context));
        assertTrue(prefs.edit().putBoolean(AutomationPrefs.ENABLED_PLACE_VIBRATE, true).commit());
        assertTrue(PlaceSoundController.reconcile(context)); assertQuiet(media);
        PlaceStore.remove(context, quiet.id);
        new AutomationEngine().applyContextProfiles(context, "last place removed");
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals(alarm, audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        assertFalse(PlaceSoundController.ownsSound(context));
    }

    @Test public void lastExitRestoresExactSoundWithoutApplyingEnabledWorkPreset() {
        assumeTrue("Observe original audible ring indices", previousRinger == AudioManager.RINGER_MODE_NORMAL);
        int alarm = setAudibleBaseline();
        changedRingVolumes = true;
        audio.setStreamVolume(AudioManager.STREAM_RING,
                audio.getStreamMaxVolume(AudioManager.STREAM_RING), AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION,
                audio.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION), AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
        int ring = audio.getStreamVolume(AudioManager.STREAM_RING);
        int notifications = audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
        int media = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        Place work = place(Place.KIND_WORK, 40.0, false, "", "");
        Place quiet = place(Place.KIND_QUIET, 40.0001, true, "", "");
        PlaceStore.save(context, Arrays.asList(work, quiet));
        inside(work, true); inside(quiet, true);
        assertTrue(prefs.edit().putBoolean(AutomationPrefs.ENABLED_CONTEXT, true).commit());
        AutomationEngine engine = new AutomationEngine();
        engine.applyContextProfiles(context, "quiet inside Work");
        assertQuiet(media);
        inside(quiet, false);
        engine.applyContextProfiles(context, "quiet exit inside Work");
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals(alarm, audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertEquals(ring, audio.getStreamVolume(AudioManager.STREAM_RING));
        assertEquals("Work's 50% preset must not overwrite the restored volume", notifications,
                audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION));
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        assertFalse(PlaceSoundController.ownsSound(context));
    }

    @Test public void truckSnapshotWhileQuietNeverSavesMutedNotificationIndex() throws Exception {
        setAudibleBaseline();
        int media = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(quiet)); inside(quiet, true);
        assertTrue(PlaceSoundController.reconcile(context)); assertQuiet(media);
        AutomationEngine engine = new AutomationEngine();
        Method snapshot = AutomationEngine.class.getDeclaredMethod("snapshotTruckState", Context.class);
        snapshot.setAccessible(true); snapshot.invoke(engine, context);
        assertEquals(-1, prefs.getInt(AutomationPrefs.TRUCK_PREV_NOTIFICATION, -2));
        // This fixture tests audio restoration only; don't invoke the unrelated root timeout writer.
        assertTrue(prefs.edit().remove(AutomationPrefs.TRUCK_PREV_TIMEOUT_MS).commit());
        inside(quiet, false); assertFalse(PlaceSoundController.reconcile(context));
        Method restore = AutomationEngine.class.getDeclaredMethod("restoreTruckState", Context.class);
        restore.setAccessible(true); restore.invoke(engine, context);
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
    }

    @Test public void alarmVolumeAndMuteStateStayUnchangedAcrossRepeatedQuietReconcile() {
        int alarm = setAudibleBaseline();
        int media = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(quiet)); inside(quiet, true);
        for (int i = 0; i < 3; i++) {
            assertTrue(PlaceSoundController.reconcile(context)); assertQuiet(media);
        }
        inside(quiet, false); assertFalse(PlaceSoundController.reconcile(context));
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        assertEquals("Vibrate must preserve alarm mute state", previousAlarmMuted,
                audio.isStreamMute(AudioManager.STREAM_ALARM));
        assertEquals(alarm, audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
    }

    @Test public void unselectedAndDisabledPlacesCannotAcquireSound() {
        Place home = place(Place.KIND_HOME, 40.0, false, "", "");
        Place disabled = new Place(UUID.randomUUID().toString(), Place.KIND_QUIET, "Disabled",
                40.0, -90.0, 250, false, "", "", true);
        PlaceStore.save(context, Arrays.asList(home, disabled));
        inside(home, true); inside(disabled, true);
        assertFalse(PlaceStore.hasVibratePlaces(context));
        assertFalse(PlaceStore.vibrateInside(context));
        assertFalse(PlaceSoundController.reconcile(context));
    }

    @Test public void stalePlaceBroadcastCannotAcquireSoundOrRewritePresence() {
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(quiet));
        Intent stale = new Intent(AutomationEngine.ACTION_GEOFENCE)
                .putExtra("place_id", UUID.randomUUID().toString())
                .putExtra("place_kind", Place.KIND_QUIET)
                .putExtra(LocationManager.KEY_PROXIMITY_ENTERING, true);
        int ringer = audio.getRingerMode();
        new AutomationEngine().handleBroadcast(context, stale);
        assertEquals(ringer, audio.getRingerMode());
        assertFalse(PlaceStore.vibrateInside(context));
        assertFalse(PlaceSoundController.ownsSound(context));
        assertTrue(prefs.getString(AutomationPrefs.LAST_LOG, "").contains("stale saved-place event"));
    }

    @Test public void partialNearbyWifiCannotFalselyExitQuietPlaceButDistantMatchCan() {
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "QuietWifi", "00:11:22:33:44:55");
        Place nearby = place(Place.KIND_HOME, 40.0001, false, "NearbyWifi", "00:11:22:33:44:66");
        Place distant = place(Place.KIND_WORK, 41.0, false, "DistantWifi", "00:11:22:33:44:77");
        PlaceStore.save(context, Arrays.asList(quiet, nearby, distant)); inside(quiet, true);
        PlaceStore.WifiUpdate partial = PlaceStore.updateInsideStatesFromWifi(context,
                Collections.singletonList(new WifiFingerprint(nearby.wifiSsid, nearby.wifiBssid)));
        assertTrue(partial.matched); assertFalse(partial.vibratePresenceResolved);
        assertTrue(PlaceStore.vibrateInside(context));
        inside(quiet, false);
        PlaceStore.WifiUpdate notEntered = PlaceStore.updateInsideStatesFromWifi(context,
                Collections.singletonList(new WifiFingerprint(nearby.wifiSsid, nearby.wifiBssid)));
        assertFalse(notEntered.vibratePresenceResolved);
        assertFalse("Nearby Wi-Fi must not invent entry", PlaceStore.vibrateInside(context));
        inside(quiet, true);
        PlaceStore.WifiUpdate away = PlaceStore.updateInsideStatesFromWifi(context,
                Collections.singletonList(new WifiFingerprint(distant.wifiSsid, distant.wifiBssid)));
        assertTrue(away.vibratePresenceResolved);
        assertFalse(PlaceStore.vibrateInside(context));
    }

    @Test public void wifiEditPreservesOptInAndPerPlaceOptOutAppliesImmediately() {
        Place home = place(Place.KIND_HOME, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(home)); inside(home, true);
        PlaceStore.attachWifi(context, home.id, new WifiFingerprint("HomeWifi", "00:11:22:33:44:55"));
        assertTrue(PlaceStore.load(context).get(0).vibrate);
        assertTrue(PlaceStore.vibrateInside(context));
        PlaceStore.setVibrate(context, home.id, false);
        assertFalse(PlaceStore.vibrateInside(context));
        assertFalse(PlaceStore.hasVibratePlaces(context));
    }

    @Test public void schemaSixAcceptsQuietAndFlagsButRejectsMalformedFlag() throws Exception {
        Place quiet = place(Place.KIND_QUIET, 40.0, true, "", "");
        PlaceStore.save(context, Collections.singletonList(quiet));
        JSONObject backup = backup();
        assertEquals(6, backup.getInt("schemaVersion"));
        assertEquals(Place.KIND_QUIET, backup.getJSONArray("places").getJSONObject(0).getString("kind"));
        validate(backup);
        backup.getJSONArray("places").getJSONObject(0).put("vibrate", "true");
        try { validate(backup); fail("String flags must be rejected"); }
        catch (InvocationTargetException expected) {
            assertTrue(expected.getCause() instanceof IllegalArgumentException);
        }
    }

    @Test @SuppressWarnings("unchecked") public void schemaFiveWithoutNewFieldsImportsVibrateOff() throws Exception {
        Place home = place(Place.KIND_HOME, 40.0, false, "", "");
        Place work = place(Place.KIND_WORK, 41.0, false, "", "");
        PlaceStore.save(context, Arrays.asList(home, work));
        JSONObject legacy = backup().put("schemaVersion", 5);
        legacy.getJSONObject("preferences").remove(AutomationPrefs.ENABLED_PLACE_VIBRATE);
        for (int i = 0; i < legacy.getJSONArray("places").length(); i++) {
            legacy.getJSONArray("places").getJSONObject(i).remove("vibrate");
        }
        Object validated = validate(legacy);
        Field booleansField = validated.getClass().getDeclaredField("booleans");
        booleansField.setAccessible(true);
        Map<String, Boolean> booleans = (Map<String, Boolean>) booleansField.get(validated);
        assertEquals(Boolean.FALSE, booleans.get(AutomationPrefs.ENABLED_PLACE_VIBRATE));
        Field placesField = validated.getClass().getDeclaredField("places");
        placesField.setAccessible(true);
        List<Place> places = (List<Place>) placesField.get(validated);
        assertEquals(2, places.size());
        for (Place place : places) assertFalse(place.vibrate);
    }

    private int setAudibleBaseline() {
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.getRingerMode());
        previousAlarm = audio.getStreamVolume(AudioManager.STREAM_ALARM);
        previousAlarmMuted = audio.isStreamMute(AudioManager.STREAM_ALARM);
        return previousAlarm;
    }

    private void assertQuiet(int media) {
        assertEquals(AudioManager.RINGER_MODE_VIBRATE, audio.getRingerMode());
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_RING));
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION));
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_SYSTEM));
        assertEquals("Vibrate must preserve alarm volume", previousAlarm,
                audio.getStreamVolume(AudioManager.STREAM_ALARM));
        assertEquals("Vibrate must preserve alarm mute state", previousAlarmMuted,
                audio.isStreamMute(AudioManager.STREAM_ALARM));
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC));
    }

    private void inside(Place place, boolean inside) {
        assertTrue(prefs.edit().putBoolean(AutomationPrefs.insideKey(place.id), inside).commit());
    }

    private static Place place(String kind, double latitude, boolean vibrate, String ssid, String bssid) {
        return new Place(UUID.randomUUID().toString(), kind, Place.kindLabel(kind), latitude,
                -90.0, 250, true, ssid, bssid, vibrate);
    }

    private JSONObject backup() throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        Method method = SettingsTransfer.class.getDeclaredMethod("createBackupJson", Context.class,
                PackageInfo.class, long.class, String.class, long.class);
        method.setAccessible(true);
        return (JSONObject) method.invoke(null, context, info, 34L, "0".repeat(64), System.currentTimeMillis());
    }

    private static Object validate(JSONObject backup) throws Exception {
        Method method = SettingsTransfer.class.getDeclaredMethod("validateBackup", JSONObject.class);
        method.setAccessible(true); return method.invoke(null, backup);
    }

    private static void shell(String command) throws Exception {
        try (ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(command);
             FileInputStream stream = new FileInputStream(descriptor.getFileDescriptor())) {
            byte[] buffer = new byte[4096];
            while (stream.read(buffer) != -1) { /* Wait for the command to finish. */ }
        }
    }
}
