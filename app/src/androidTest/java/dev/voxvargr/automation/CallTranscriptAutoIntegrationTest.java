package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.telephony.TelephonyManager;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Isolated emulator framework checks; no recording, desktop, or real tailnet is used. */
@RunWith(AndroidJUnit4.class)
public final class CallTranscriptAutoIntegrationTest {
    private static final String TREE = "content://vox-autotest/tree/fixture";
    private static final String[] NOTICE_IDENTITIES = {"autotest-notice-complete",
            "autotest-notice-failure-suppressed", "autotest-notice-complete-suppressed",
            "autotest-notice-failure"};
    private Context context;
    private SharedPreferences auto;
    private SharedPreferences options;
    private Map<String, ?> savedAuto;
    private Map<String, ?> savedOptions;
    private CallTranscriptStore store;

    @Before public void setup() throws Exception {
        // These fixtures change scheduling/preferences and must never run on a phone.
        assumeTrue("Use a disposable Android emulator", "ranchu".equals(Build.HARDWARE)
                || "goldfish".equals(Build.HARDWARE));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        auto = context.getSharedPreferences("call_transcript_auto", Context.MODE_PRIVATE);
        options = CallTranscriptOptions.prefs(context);
        savedAuto = new HashMap<>(auto.getAll());
        savedOptions = new HashMap<>(options.getAll());
        context.getSystemService(JobScheduler.class).cancel(CallTranscriptAuto.JOB_ID);
        assertTrue(auto.edit().clear().commit());
        assertTrue(options.edit().clear().commit());
        store = new CallTranscriptStore(context, "-autotest");
        store.clearJournal();
        shell("pm grant " + context.getPackageName() + " " + Manifest.permission.READ_PHONE_STATE);
    }

    @After public void cleanup() {
        if (context != null) context.getSystemService(JobScheduler.class)
                .cancel(CallTranscriptAuto.JOB_ID);
        if (context != null) {
            NotificationManager notices = context.getSystemService(NotificationManager.class);
            for (String identity : NOTICE_IDENTITIES) notices.cancel("vox-call-" + identity, 7405);
        }
        if (store != null) store.clearJournal();
        if (auto != null && savedAuto != null) restore(auto, savedAuto);
        if (options != null && savedOptions != null) restore(options, savedOptions);
    }

    @Test public void defaultOffDoesNotScheduleAndDisableCancelsPendingJob() throws Exception {
        assertFalse(CallTranscriptAuto.enabled(context));
        CallTranscriptAuto.reconcile(context);
        assertNull(context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID));
        seedFutureOpportunity();
        CallTranscriptAuto.reconcile(context);
        assertNotNull(context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID));
        CallTranscriptAuto.setEnabled(context, false);
        assertFalse(CallTranscriptAuto.enabled(context));
        assertFalse(auto.getBoolean("work_pending", true));
        assertNull(context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID));
    }

    @Test public void enablingRequiresRecordingFolderBeforeItCanQueueWork() {
        try {
            CallTranscriptAuto.setEnabled(context, true);
            fail("An unconfigured automatic pipeline must not be enabled");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Recordings/calls"));
        }
        assertFalse(CallTranscriptAuto.enabled(context));
        assertNull(context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID));
    }

    @Test public void opportunityUsesPersistedRegularNetworkJobAndKeepsItsDelay() throws Exception {
        seedFutureOpportunity();
        CallTranscriptAuto.reconcile(context);
        JobInfo first = context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID);
        assertNotNull(first);
        assertEquals(new ComponentName(context, CallTranscriptAutoJobService.class), first.getService());
        assertTrue(first.isPersisted());
        assertTrue("The future test opportunity must retain at least five seconds", first.getMinLatencyMillis() >= 5_000L);
        assertNotNull(first.getRequiredNetwork());
        assertFalse(first.isPeriodic());
        assertFalse(first.isExpedited());
        if (Build.VERSION.SDK_INT >= 34) assertFalse(first.isUserInitiated());
        CallTranscriptAuto.reconcile(context);
        JobInfo second = context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID);
        assertNotNull(second);
        assertEquals("App resume must not replace/defer an already queued job",
                first.getMinLatencyMillis(), second.getMinLatencyMillis());
    }

    @Test public void answeredCallEndCreatesFiveSecondOpportunityAndDuplicateIdleIsInert() {
        seedFutureOpportunity();
        assertTrue(auto.edit().putBoolean("work_pending", false).commit());
        CallTranscriptAuto.onPhoneState(context, phoneState(TelephonyManager.EXTRA_STATE_OFFHOOK));
        assertTrue(auto.getBoolean("saw_offhook", false));
        assertNull(context.getSystemService(JobScheduler.class).getPendingJob(CallTranscriptAuto.JOB_ID));

        long beforeIdle = System.currentTimeMillis();
        long elapsedBeforeIdle = SystemClock.elapsedRealtime();
        CallTranscriptAuto.onPhoneState(context, phoneState(TelephonyManager.EXTRA_STATE_IDLE));
        long due = auto.getLong("not_before_ms", 0L);
        long generation = auto.getLong("generation", 0L);
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        JobInfo scheduled = scheduler.getPendingJob(CallTranscriptAuto.JOB_ID);
        // Cancel before assertions so even an unusually slow emulator cannot start this fixture.
        scheduler.cancel(CallTranscriptAuto.JOB_ID);
        assertNotNull(scheduled);
        assertTrue("A call-end opportunity must wait at least five seconds", due >= beforeIdle + 5_000L);
        assertTrue("Clock changes cannot shorten the call-end settling delay",
                auto.getLong("not_before_elapsed_ms", 0L) >= elapsedBeforeIdle + 5_000L);
        assertTrue(scheduled.getMinLatencyMillis() > 0L);
        assertTrue(scheduled.isPersisted());
        assertFalse(auto.getBoolean("saw_offhook", true));
        assertTrue(auto.getBoolean("work_pending", false));

        CallTranscriptAuto.onPhoneState(context, phoneState(TelephonyManager.EXTRA_STATE_IDLE));
        assertEquals("Duplicate idle must not postpone work", due, auto.getLong("not_before_ms", 0L));
        assertEquals("Duplicate idle must not create another generation", generation,
                auto.getLong("generation", 0L));
        assertNull("Duplicate idle must not create a second job", scheduler.getPendingJob(CallTranscriptAuto.JOB_ID));
    }

    @Test public void outcomesAreDurableDeduplicatedAndBoundToSelectedTree() throws Exception {
        JSONObject saved = row("saved_ack_pending", TREE, "fixture-success");
        JSONObject failed = row("worker_failed", TREE, "fixture-failure");
        JSONObject retrying = row("processing", TREE, "fixture-retry");
        JSONObject elsewhere = row("saved", TREE + "-other", "fixture-other");
        JSONObject journal = new JSONObject().put("schema", 1).put("jobs",
                new JSONArray().put(saved).put(failed).put(retrying).put(elsewhere));
        store.saveJournal(journal);
        // Notice options default Off, so this exercises durable policy without posting.
        CallTranscriptOptions.deliverOutcomes(context, store, journal, TREE);
        JSONObject reopened = store.journal();
        assertEquals("complete", reopened.getJSONArray("jobs").getJSONObject(0).getString("outcome_consumed"));
        assertEquals("failure", reopened.getJSONArray("jobs").getJSONObject(1).getString("outcome_consumed"));
        assertFalse(reopened.getJSONArray("jobs").getJSONObject(2).has("outcome_consumed"));
        assertFalse(reopened.getJSONArray("jobs").getJSONObject(3).has("outcome_consumed"));
        reopened.getJSONArray("jobs").getJSONObject(0).put("state", "saved");
        store.saveJournal(reopened);
        String before = store.journal().toString();
        CallTranscriptOptions.deliverOutcomes(context, store, reopened, TREE);
        assertEquals("ACK completion must not consume a second success notice", before, store.journal().toString());
    }

    @Test public void migrationConsumesHistoricalOutcomesAndKeepsFutureCompletionEligible() throws Exception {
        JSONObject journal = new JSONObject().put("schema", 1).put("jobs", new JSONArray()
                .put(row("saved", TREE, "fixture-historical-success"))
                .put(row("worker_failed", TREE, "fixture-historical-failure"))
                .put(row("conflict", TREE + "-other", "fixture-historical-conflict"))
                .put(row("processing", TREE, "fixture-future-completion")));
        store.saveJournal(journal);
        CallTranscriptOptions.initializeOutcomes(store, journal);
        JSONObject migrated = store.journal();
        assertTrue(migrated.getBoolean("outcomes_initialized"));
        JSONArray rows = migrated.getJSONArray("jobs");
        assertEquals("complete", rows.getJSONObject(0).getString("outcome_consumed"));
        assertEquals("failure", rows.getJSONObject(1).getString("outcome_consumed"));
        assertEquals("failure", rows.getJSONObject(2).getString("outcome_consumed"));
        assertFalse(rows.getJSONObject(3).has("outcome_consumed"));
        rows.getJSONObject(3).put("state", "saved");
        store.saveJournal(migrated);
        CallTranscriptOptions.initializeOutcomes(store, migrated);
        assertFalse("Migration must not consume later completions", rows.getJSONObject(3).has("outcome_consumed"));
        CallTranscriptOptions.deliverOutcomes(context, store, migrated, TREE);
        assertEquals("complete", store.journal().getJSONArray("jobs")
                .getJSONObject(3).getString("outcome_consumed"));
    }

    @Test public void completionAndFailureSwitchesPostIndependentPrivateGenericNoticesOnce() throws Exception {
        if (Build.VERSION.SDK_INT >= 33) {
            shell("pm grant " + context.getPackageName() + " " + Manifest.permission.POST_NOTIFICATIONS);
        }
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        assumeTrue("Allow notifications on the isolated emulator", notices.areNotificationsEnabled());
        for (String identity : NOTICE_IDENTITIES) notices.cancel("vox-call-" + identity, 7405);
        JSONObject success = row("saved_ack_pending", TREE, NOTICE_IDENTITIES[0])
                .put("name", "PRIVATE_CALLEE_123.oga");
        JSONObject failureSuppressed = row("worker_failed", TREE, NOTICE_IDENTITIES[1]);
        JSONObject journal = new JSONObject().put("schema", 1).put("outcomes_initialized", true)
                .put("jobs", new JSONArray().put(success).put(failureSuppressed));
        assertTrue(options.edit().putBoolean(CallTranscriptOptions.NOTIFY_COMPLETE, true)
                .putBoolean(CallTranscriptOptions.NOTIFY_FAILURE, false).commit());
        CallTranscriptOptions.deliverOutcomes(context, store, journal, TREE);
        StatusBarNotification complete = waitForNotice(NOTICE_IDENTITIES[0]);
        assertNotNull("Enabled completion notice must reach Android", complete);
        assertNull(findNotice(NOTICE_IDENTITIES[1]));
        assertEquals(Notification.VISIBILITY_PRIVATE, complete.getNotification().visibility);
        assertEquals("Call transcript ready", complete.getNotification().extras
                .getCharSequence(Notification.EXTRA_TITLE).toString());
        assertEquals("Verified transcript saved beside its recording.", complete.getNotification()
                .extras.getCharSequence(Notification.EXTRA_TEXT).toString());

        JSONObject completeSuppressed = row("saved", TREE, NOTICE_IDENTITIES[2]);
        JSONObject failed = row("conflict", TREE, NOTICE_IDENTITIES[3])
                .put("name", "PRIVATE_CALLEE_456.oga");
        journal.getJSONArray("jobs").put(completeSuppressed).put(failed);
        assertTrue(options.edit().putBoolean(CallTranscriptOptions.NOTIFY_COMPLETE, false)
                .putBoolean(CallTranscriptOptions.NOTIFY_FAILURE, true).commit());
        CallTranscriptOptions.deliverOutcomes(context, store, journal, TREE);
        StatusBarNotification failure = waitForNotice(NOTICE_IDENTITIES[3]);
        assertNotNull("Enabled failure notice must reach Android", failure);
        assertNull(findNotice(NOTICE_IDENTITIES[2]));
        assertEquals(Notification.VISIBILITY_PRIVATE, failure.getNotification().visibility);
        assertEquals("Call transcript needs attention", failure.getNotification().extras
                .getCharSequence(Notification.EXTRA_TITLE).toString());
        assertEquals("Open Call transcripts in Vox to review the failed or conflicting recording.",
                failure.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT).toString());

        notices.cancel("vox-call-" + NOTICE_IDENTITIES[0], 7405);
        notices.cancel("vox-call-" + NOTICE_IDENTITIES[3], 7405);
        CallTranscriptOptions.deliverOutcomes(context, store, store.journal(), TREE);
        SystemClock.sleep(200L);
        for (String identity : NOTICE_IDENTITIES) assertNull("No consumed outcome may post again", findNotice(identity));
    }

    @SuppressWarnings("deprecation")
    private void seedFutureOpportunity() {
        TelephonyManager phone = context.getSystemService(TelephonyManager.class);
        assumeTrue("Emulator telephony must be idle", phone != null
                && phone.getCallState() == TelephonyManager.CALL_STATE_IDLE);
        assertTrue(auto.edit().putBoolean("enabled", true).putBoolean("work_pending", true)
                .putLong("not_before_ms", System.currentTimeMillis() + 60_000L)
                .putLong("generation", 1L).putInt("settle_remaining", 3).commit());
    }

    private static JSONObject row(String state, String tree, String source) throws Exception {
        return new JSONObject().put("state", state).put("tree_uri", tree)
                .put("source_id", source).put("uri", "content://vox-autotest/" + source);
    }

    private static Intent phoneState(String state) {
        return new Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                .putExtra(TelephonyManager.EXTRA_STATE, state);
    }

    private StatusBarNotification waitForNotice(String identity) {
        long deadline = SystemClock.elapsedRealtime() + 3_000L;
        StatusBarNotification found;
        do {
            found = findNotice(identity);
            if (found != null) return found;
            SystemClock.sleep(25L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return null;
    }

    private StatusBarNotification findNotice(String identity) {
        for (StatusBarNotification notice : context.getSystemService(NotificationManager.class)
                .getActiveNotifications()) {
            if (notice.getId() == 7405 && ("vox-call-" + identity).equals(notice.getTag())) {
                assertEquals(R.drawable.ic_stat_vox_transfer, notice.getNotification().getSmallIcon().getResId());
                return notice;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void restore(SharedPreferences preferences, Map<String, ?> values) {
        SharedPreferences.Editor edit = preferences.edit().clear();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Boolean) edit.putBoolean(entry.getKey(), (Boolean) value);
            else if (value instanceof Integer) edit.putInt(entry.getKey(), (Integer) value);
            else if (value instanceof Long) edit.putLong(entry.getKey(), (Long) value);
            else if (value instanceof Float) edit.putFloat(entry.getKey(), (Float) value);
            else if (value instanceof String) edit.putString(entry.getKey(), (String) value);
            else if (value instanceof Set) edit.putStringSet(entry.getKey(), (Set<String>) value);
            else throw new IllegalStateException("Unexpected fixture preference type");
        }
        assertTrue(edit.commit());
    }

    private static String shell(String command) throws Exception {
        try (ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(command);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}
