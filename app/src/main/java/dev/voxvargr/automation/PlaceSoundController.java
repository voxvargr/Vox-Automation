package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;

/** Uses Android's vibrate mode without changing media, in-call or alarm volume. */
final class PlaceSoundController {
    private static final String ACTIVE = "place_sound_active";
    private static final String PREV_RINGER = "place_sound_previous_ringer";

    static boolean enabled(Context context) {
        return AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_PLACE_VIBRATE, false);
    }

    static boolean desired(Context context) {
        return enabled(context) && PlaceStore.vibrateInside(context);
    }

    static boolean ownsSound(Context context) {
        return desired(context) || AutomationPrefs.get(context).getBoolean(ACTIVE, false);
    }

    static synchronized boolean reconcile(Context context) {
        boolean desired = desired(context);
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (!desired && !prefs.getBoolean(ACTIVE, false)) return false;
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return true;
        try {
            return PlaceSoundSession.reconcile(desired, new PlaceSoundSession.Audio() {
                @Override public int ringerMode() { return audio.getRingerMode(); }
                @Override public void setRingerMode(int mode) { audio.setRingerMode(mode); }
            }, new PlaceSoundSession.Store() {
                @Override public PlaceSoundSession.Snapshot load() {
                    if (!prefs.getBoolean(ACTIVE, false)) return null;
                    if (!prefs.contains(PREV_RINGER)) {
                        throw new IllegalStateException("Saved sound settings are incomplete");
                    }
                    return new PlaceSoundSession.Snapshot(prefs.getInt(PREV_RINGER, 2));
                }
                @Override public void save(PlaceSoundSession.Snapshot snapshot) {
                    if (!prefs.edit().putBoolean(ACTIVE, true)
                            .putInt(PREV_RINGER, snapshot.ringerMode).commit()) {
                        throw new IllegalStateException("Sound settings could not be saved");
                    }
                }
                @Override public void clear() {
                    if (!prefs.edit().remove(ACTIVE).remove(PREV_RINGER).commit()) {
                        throw new IllegalStateException("Sound restoration could not be saved");
                    }
                }
            });
        } catch (RuntimeException e) {
            String message = e instanceof SecurityException
                    ? "Places sound change needs Android Do Not Disturb access; open Sound control access under Places."
                    : "Places sound change pending: " + e.getMessage();
            // Repeated health/location events should not fill the log with an unchanged error.
            if (!prefs.getString(AutomationPrefs.LAST_LOG, "").endsWith(message)) {
                AutomationPrefs.log(context, message);
            }
            return true;
        }
    }

    private PlaceSoundController() { }
}
