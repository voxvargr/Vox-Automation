package dev.voxvargr.automation;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class PlaceSoundSessionTest {
    @Test public void inactiveWithoutSnapshotDoesNotReadOrWriteAudio() {
        FakeAudio audio = new FakeAudio(2);
        audio.failReads = true;
        FakeStore store = new FakeStore();

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(0, store.saves);
        assertEquals(0, store.clears);
        assertTrue(audio.writes.isEmpty());
    }

    @Test public void overlappingPlacesAndRepeatedEventsShareTheFirstSnapshot() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();

        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        PlaceSoundSession.Snapshot first = store.snapshot;
        assertEquals(1, audio.mode);
        // Entering another selected place, or leaving only one of two, stays desired.
        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        assertSame(first, store.snapshot);
        assertEquals(1, store.saves);
        assertEquals(1, audio.writes.size());

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(2, audio.mode);
        assertNull(store.snapshot);
    }

    @Test public void restoresNormalSilentAndVibrateOriginalModes() {
        for (int originalMode : new int[]{0, 1, 2}) {
            FakeAudio audio = new FakeAudio(originalMode);
            FakeStore store = new FakeStore();
            assertTrue(PlaceSoundSession.reconcile(true, audio, store));
            assertEquals(1, audio.mode);
            assertFalse(PlaceSoundSession.reconcile(false, audio, store));
            assertEquals(originalMode, audio.mode);
            assertNull(store.snapshot);
            if (originalMode == 1) assertTrue(audio.writes.isEmpty());
        }
    }

    @Test public void manualModeChangeIsPreservedOnRelease() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        PlaceSoundSession.reconcile(true, audio, store);
        audio.mode = 0; // User chooses silent instead of the place's vibrate mode.
        audio.writes.clear();

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(0, audio.mode);
        assertTrue(audio.writes.isEmpty());
        assertNull(store.snapshot);
    }

    @Test public void failedSnapshotPersistencePreventsAllSystemWrites() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        store.failSave = true;

        assertThrows(IllegalStateException.class,
                () -> PlaceSoundSession.reconcile(true, audio, store));
        assertEquals(2, audio.mode);
        assertTrue(audio.writes.isEmpty());
        assertNull(store.snapshot);
    }

    @Test public void snapshotIsDurableBeforeTheFirstAudioWrite() {
        FakeStore store = new FakeStore();
        FakeAudio audio = new FakeAudio(2);
        audio.beforeWrite = () -> {
            assertNotNull(store.snapshot);
            assertEquals(2, store.snapshot.ringerMode);
        };
        PlaceSoundSession.reconcile(true, audio, store);
        assertEquals(1, store.saves);
    }

    @Test public void deniedRingerWriteRetainsSnapshotAndCanRetryAfterPermissionGrant() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        audio.denyRinger = true;

        assertThrows(SecurityException.class,
                () -> PlaceSoundSession.reconcile(true, audio, store));
        assertNotNull(store.snapshot);
        assertEquals(2, audio.mode);
        audio.denyRinger = false;

        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        assertEquals(1, store.saves);
        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(2, audio.mode);
    }

    @Test public void leavingAfterDeniedEntryClearsSnapshotWithoutAnAudioWrite() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        audio.denyRinger = true;
        assertThrows(SecurityException.class,
                () -> PlaceSoundSession.reconcile(true, audio, store));

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertTrue(audio.writes.isEmpty());
        assertNull(store.snapshot);
        assertEquals(2, audio.mode);
    }

    @Test public void silentlyIgnoredAudioWriteIsNotReportedAsSuccess() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        audio.ignoreRinger = true;

        assertThrows(IllegalStateException.class,
                () -> PlaceSoundSession.reconcile(true, audio, store));
        assertNotNull(store.snapshot);
        assertEquals(2, audio.mode);
        audio.ignoreRinger = false;
        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        assertEquals(1, store.saves);
    }

    @Test public void restartUsesTheSavedOriginalStateInsteadOfSnapshottingVibrate() {
        FakeAudio audio = new FakeAudio(1);
        FakeStore store = new FakeStore();
        store.snapshot = new PlaceSoundSession.Snapshot(2);

        assertTrue(PlaceSoundSession.reconcile(true, audio, store));
        assertEquals(0, store.saves);
        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(2, audio.mode);
    }

    @Test public void failedRestorationRetainsOwnershipForLaterRetry() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        PlaceSoundSession.reconcile(true, audio, store);
        audio.denyRinger = true;

        assertThrows(SecurityException.class,
                () -> PlaceSoundSession.reconcile(false, audio, store));
        assertNotNull(store.snapshot);
        assertEquals(1, audio.mode);
        audio.denyRinger = false;

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(2, audio.mode);
    }

    @Test public void ignoredRestorationRetainsTheSnapshot() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        PlaceSoundSession.reconcile(true, audio, store);
        audio.ignoreRinger = true;

        assertThrows(IllegalStateException.class,
                () -> PlaceSoundSession.reconcile(false, audio, store));
        assertNotNull(store.snapshot);
        assertEquals(1, audio.mode);
    }

    @Test public void failedClearCanRetryWithoutChangingAlreadyRestoredAudio() {
        FakeAudio audio = new FakeAudio(2);
        FakeStore store = new FakeStore();
        PlaceSoundSession.reconcile(true, audio, store);
        store.failClear = true;

        assertThrows(IllegalStateException.class,
                () -> PlaceSoundSession.reconcile(false, audio, store));
        assertEquals(2, audio.mode);
        assertNotNull(store.snapshot);
        audio.writes.clear();
        store.failClear = false;

        assertFalse(PlaceSoundSession.reconcile(false, audio, store));
        assertTrue(audio.writes.isEmpty());
        assertNull(store.snapshot);
    }

    @Test public void unavailableAudioDuringRecoveryDoesNotDiscardTheSnapshot() {
        FakeAudio audio = new FakeAudio(1);
        FakeStore store = new FakeStore();
        store.snapshot = new PlaceSoundSession.Snapshot(2);
        audio.failReads = true;

        assertThrows(IllegalStateException.class,
                () -> PlaceSoundSession.reconcile(false, audio, store));
        assertNotNull(store.snapshot);
        assertEquals(0, store.clears);
    }

    private static final class FakeAudio implements PlaceSoundSession.Audio {
        int mode;
        boolean denyRinger;
        boolean ignoreRinger;
        boolean failReads;
        Runnable beforeWrite = () -> { };
        final List<Integer> writes = new ArrayList<>();

        FakeAudio(int mode) { this.mode = mode; }

        @Override public int ringerMode() {
            if (failReads) throw new IllegalStateException("audio unavailable");
            return mode;
        }

        @Override public void setRingerMode(int value) {
            beforeWrite.run();
            if (denyRinger) throw new SecurityException("ringer denied");
            writes.add(value);
            if (!ignoreRinger) mode = value;
        }
    }

    private static final class FakeStore implements PlaceSoundSession.Store {
        PlaceSoundSession.Snapshot snapshot;
        int saves;
        int clears;
        boolean failSave;
        boolean failClear;

        @Override public PlaceSoundSession.Snapshot load() { return snapshot; }

        @Override public void save(PlaceSoundSession.Snapshot value) {
            if (failSave) throw new IllegalStateException("snapshot not durable");
            snapshot = value;
            saves++;
        }

        @Override public void clear() {
            if (failClear) throw new IllegalStateException("snapshot clear not durable");
            snapshot = null;
            clears++;
        }
    }
}
