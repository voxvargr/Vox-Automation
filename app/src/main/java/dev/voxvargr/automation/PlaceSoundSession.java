package dev.voxvargr.automation;

/** Durable sound ownership shared by all overlapping vibrate places. No media operations. */
final class PlaceSoundSession {
    static final int VIBRATE = 1;

    interface Audio {
        int ringerMode();
        void setRingerMode(int mode);
    }

    interface Store {
        Snapshot load();
        void save(Snapshot snapshot);
        void clear();
    }

    static final class Snapshot {
        final int ringerMode;

        Snapshot(int ringerMode) {
            this.ringerMode = ringerMode;
        }
    }

    /** Returns true while a place or an unfinished restoration owns sound settings. */
    static boolean reconcile(boolean desired, Audio audio, Store store) {
        Snapshot saved = store.load();
        if (desired) {
            if (saved == null) {
                saved = new Snapshot(audio.ringerMode());
                // Persist before the first system write, including across process death/reboot.
                store.save(saved);
            }
            if (audio.ringerMode() != VIBRATE) audio.setRingerMode(VIBRATE);
            if (audio.ringerMode() != VIBRATE) {
                throw new IllegalStateException("Android did not enable vibrate mode");
            }
            return true;
        }
        if (saved == null) return false;

        // Respect manual changes made while inside. Retry failed restores without losing ownership.
        if (audio.ringerMode() == VIBRATE && saved.ringerMode != VIBRATE) {
            audio.setRingerMode(saved.ringerMode);
            if (audio.ringerMode() != saved.ringerMode) {
                throw new IllegalStateException("Android did not restore the sound mode");
            }
        }
        store.clear();
        return false;
    }

    private PlaceSoundSession() { }
}
