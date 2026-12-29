package dev.voxvargr.automation;

import android.Manifest;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;

/** Durable opt-in call-end opportunities. Background work always uses a regular job. */
final class CallTranscriptAuto {
    static final int JOB_ID = 0x43415554;
    static final String SCHEDULE_TOKEN = "vox_auto_schedule_token";
    private static final String PREFS = "call_transcript_auto";
    private static final String ENABLED = "enabled";
    private static final String PENDING = "work_pending";
    private static final String SAW_OFFHOOK = "saw_offhook";
    private static final String PAUSED_CALL = "paused_for_call";
    private static final String GENERATION = "generation";
    private static final String NOT_BEFORE = "not_before_ms";
    private static final String NOT_BEFORE_ELAPSED = "not_before_elapsed_ms";
    private static final String DEADLINE_BOOT = "not_before_boot_count";
    private static final String SETTLE = "settle_remaining";
    private static final String RETRIES = "pending_passes";
    private static final String TOKEN = "schedule_token";
    private static final String ERROR = "schedule_error";
    private static long activeToken = -1L;

    private CallTranscriptAuto() { }

    static boolean enabled(Context context) { return false; }

    static boolean hasPhonePermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    static synchronized void setEnabled(Context context, boolean value) {
        if (value) throw new IllegalStateException("The desktop transcript pipeline is retired. Use Phone+ on-device transcription.");
        if (!value) {
            prefs(context).edit().putBoolean(ENABLED, false).putBoolean(PENDING, false)
                    .putBoolean(SAW_OFFHOOK, false).putBoolean(PAUSED_CALL, false)
                    .remove(ERROR).putInt(SETTLE, 0)
                    .putLong(GENERATION, generation(context) + 1L).commit();
            cancelScheduled(context);
            CallTranscriptManager.get(context).cancelAutomatic();
            return;
        }
        if (!hasPhonePermission(context)) {
            throw new IllegalStateException("Allow Phone permission to detect when a call ends");
        }
        try {
            CallTranscriptManager.get(context).validateReadyForSchedule();
        } catch (Exception failure) {
            throw new IllegalStateException(failure.getMessage() == null
                    ? "Choose the recordings folder and Tailscale desktop first"
                    : failure.getMessage(), failure);
        }
        if (!prefs(context).edit().putBoolean(ENABLED, true)
                .putBoolean(SAW_OFFHOOK, aggregateState(context) == CallTranscriptAutoPolicy.OFFHOOK)
                .commit()) {
            throw new IllegalStateException("Android could not save automatic transcription settings");
        }
        requestCallScan(context);
    }

    static synchronized void onPhoneState(Context context, Intent intent) {
        if (!enabled(context) || !hasPhonePermission(context)) return;
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        int announced = TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)
                ? CallTranscriptAutoPolicy.OFFHOOK
                : TelephonyManager.EXTRA_STATE_RINGING.equals(state)
                ? CallTranscriptAutoPolicy.RINGING
                : TelephonyManager.EXTRA_STATE_IDLE.equals(state)
                ? CallTranscriptAutoPolicy.IDLE : CallTranscriptAutoPolicy.UNKNOWN;
        if (announced == CallTranscriptAutoPolicy.UNKNOWN) return;
        SharedPreferences preferences = prefs(context);
        CallTranscriptAutoPolicy.Transition transition = CallTranscriptAutoPolicy.observe(
                preferences.getBoolean(SAW_OFFHOOK, false), announced, aggregateState(context));
        boolean wasPaused = preferences.getBoolean(PAUSED_CALL, false);
        preferences.edit().putBoolean(SAW_OFFHOOK, transition.sawOffhook)
                .putBoolean(PAUSED_CALL, transition.pause).commit();
        if (transition.pause) {
            // Do not stage a recorder's current file while another phone call is in progress.
            cancelScheduled(context);
            CallTranscriptManager.get(context).cancelAutomatic();
        } else if (transition.callEnded) {
            requestCallScan(context);
        } else if (wasPaused && announced == CallTranscriptAutoPolicy.IDLE
                && preferences.getBoolean(PENDING, false)) {
            // Resume older queued work after an unanswered ringing interruption.
            postCallDeadline(context, preferences.edit()).commit();
            scheduleIfNeeded(context, true);
        }
    }

    /** App resume, unlock, and package replacement recover durable opportunities. */
    static synchronized void reconcile(Context context) {
        if (!enabled(context)) return;
        if (!hasPhonePermission(context)) {
            cancelScheduled(context);
            CallTranscriptManager.get(context).cancelAutomatic();
            return;
        }
        SharedPreferences preferences = prefs(context);
        int aggregate = aggregateState(context);
        if (preferences.getBoolean(SAW_OFFHOOK, false)
                && aggregate == CallTranscriptAutoPolicy.IDLE) {
            preferences.edit().putBoolean(SAW_OFFHOOK, false).putBoolean(PAUSED_CALL, false).commit();
            requestCallScan(context);
        } else if (preferences.getBoolean(PAUSED_CALL, false)
                && aggregate == CallTranscriptAutoPolicy.IDLE) {
            postCallDeadline(context, preferences.edit().putBoolean(PAUSED_CALL, false)).commit();
            scheduleIfNeeded(context, true);
        } else {
            scheduleIfNeeded(context, false);
        }
    }

    static synchronized void afterBoot(Context context) {
        // A telephony observation from before reboot cannot describe a current call.
        prefs(context).edit().putBoolean(SAW_OFFHOOK, false).putBoolean(PAUSED_CALL, false).commit();
        // Catch recordings finalized before a shutdown or while this process was absent.
        if (enabled(context) && hasPhonePermission(context)) requestCallScan(context);
    }

    static synchronized void afterManualRun(Context context) {
        if (!enabled(context)) return;
        if (CallTranscriptManager.get(context).hasAutomaticPending()) {
            SharedPreferences preferences = prefs(context);
            if (!preferences.getBoolean(PENDING, false)) {
                preferences.edit().putBoolean(PENDING, true).putInt(RETRIES, 0)
                        .putLong(NOT_BEFORE, System.currentTimeMillis()
                                + CallTranscriptAutoPolicy.FIRST_RETRY_MS).commit();
            }
        }
        scheduleIfNeeded(context, false);
    }

    static synchronized void afterDesktopSelection(Context context) {
        if (enabled(context) && hasPhonePermission(context)) requestCallScan(context);
    }

    static String summary(Context context) {
        if (!enabled(context)) return "Automatic transcription is off.";
        if (!hasPhonePermission(context)) return "Automatic transcription needs Phone permission.";
        String error = prefs(context).getString(ERROR, "");
        if (!error.isEmpty()) return error;
        return prefs(context).getBoolean(PENDING, false)
                ? "Automatic work is pending; Android may defer it for network, battery, or idle limits."
                : "Automatic transcription waits for calls to end, then waits at least 5 seconds.";
    }

    /** Returns the generation owned by this slice, or -1 when there is no eligible work. */
    static synchronized long beginSlice(Context context, long scheduleToken) {
        if (!enabled(context) || !hasPhonePermission(context)
                || !prefs(context).getBoolean(PENDING, false) || activeToken >= 0L) return -1L;
        SharedPreferences preferences = prefs(context);
        if (scheduleToken != preferences.getLong(TOKEN, 0L)) {
            // Recover a process death between publishing a platform job and saving its token.
            scheduleIfNeeded(context, false);
            return -1L;
        }
        int aggregate = aggregateState(context);
        if (aggregate == CallTranscriptAutoPolicy.UNKNOWN) {
            // Keep the durable opportunity when Android cannot currently report call state.
            preferences.edit().putLong(NOT_BEFORE, System.currentTimeMillis()
                    + CallTranscriptAutoPolicy.FIRST_RETRY_MS).commit();
            scheduleIfNeeded(context, true);
            return -1L;
        }
        if (aggregate != CallTranscriptAutoPolicy.IDLE) return -1L;
        long remaining = remainingDelay(context, preferences);
        if (remaining > 0L) {
            preferences.edit().putLong(NOT_BEFORE, System.currentTimeMillis() + remaining).commit();
            scheduleIfNeeded(context, true);
            return -1L;
        }
        activeToken = scheduleToken;
        return generation(context);
    }

    static synchronized void completeSlice(Context context, long ownedGeneration,
                                           long scheduleToken, boolean wasBusy) {
        if (activeToken != scheduleToken) return;
        activeToken = -1L;
        if (!enabled(context)) return;
        SharedPreferences preferences = prefs(context);
        if (generation(context) == ownedGeneration) {
            boolean pending = wasBusy || CallTranscriptManager.get(context).hasAutomaticPending();
            int settle = wasBusy ? preferences.getInt(SETTLE, 0)
                    : Math.max(0, preferences.getInt(SETTLE, 0) - 1);
            int retries = pending ? Math.min(30, preferences.getInt(RETRIES, 0) + 1) : 0;
            long delay = CallTranscriptAutoPolicy.retryDelay(retries, settle);
            preferences.edit().putBoolean(PENDING, pending || settle > 0)
                    .putInt(SETTLE, settle).putInt(RETRIES, retries)
                    .putLong(NOT_BEFORE, System.currentTimeMillis() + delay).commit();
        }
        scheduleIfNeeded(context, true);
    }

    static synchronized boolean stopSlice(Context context, long scheduleToken) {
        if (activeToken != scheduleToken) return false;
        activeToken = -1L;
        // JobScheduler supplies its normal backoff when constraints or quota stop this slice.
        return enabled(context) && hasPhonePermission(context)
                && prefs(context).getBoolean(PENDING, false);
    }

    private static void requestCallScan(Context context) {
        SharedPreferences preferences = prefs(context);
        postCallDeadline(context, preferences.edit().putBoolean(PENDING, true)
                .putBoolean(PAUSED_CALL, false)
                .putInt(SETTLE, CallTranscriptAutoPolicy.SETTLE_PASSES).putInt(RETRIES, 0)
                .putLong(GENERATION, generation(context) + 1L)).commit();
        scheduleIfNeeded(context, true);
    }

    private static void scheduleIfNeeded(Context context, boolean replace) {
        if (!enabled(context) || !hasPhonePermission(context) || activeToken >= 0L
                || !prefs(context).getBoolean(PENDING, false)) return;
        int aggregate = aggregateState(context);
        if (aggregate != CallTranscriptAutoPolicy.IDLE
                && aggregate != CallTranscriptAutoPolicy.UNKNOWN) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        if (!replace) {
            JobInfo existing = scheduler.getPendingJob(JOB_ID);
            if (existing != null && existing.getExtras().getLong(SCHEDULE_TOKEN, 0L)
                    == prefs(context).getLong(TOKEN, 0L)) return;
        }
        long delay = remainingDelay(context, prefs(context));
        long scheduleToken = prefs(context).getLong(TOKEN, 0L) + 1L;
        PersistableBundle extras = new PersistableBundle();
        extras.putLong(SCHEDULE_TOKEN, scheduleToken);
        JobInfo job = new JobInfo.Builder(JOB_ID,
                new ComponentName(context, CallTranscriptAutoJobService.class))
                .setExtras(extras)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delay)
                .setBackoffCriteria(CallTranscriptAutoPolicy.FIRST_RETRY_MS,
                        JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
        try {
            if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) {
                prefs(context).edit().putLong(TOKEN, scheduleToken).remove(ERROR).commit();
            } else {
                schedulingFailed(context);
            }
        } catch (RuntimeException unavailable) {
            schedulingFailed(context);
        }
    }

    private static void schedulingFailed(Context context) {
        prefs(context).edit().putString(ERROR,
                "Android could not schedule automatic transcription. Open Vox again to retry.").commit();
    }

    private static SharedPreferences.Editor postCallDeadline(
            Context context, SharedPreferences.Editor editor) {
        return editor.putLong(NOT_BEFORE,
                        System.currentTimeMillis() + CallTranscriptAutoPolicy.CALL_END_DELAY_MS)
                .putLong(NOT_BEFORE_ELAPSED,
                        SystemClock.elapsedRealtime() + CallTranscriptAutoPolicy.CALL_END_DELAY_MS)
                .putInt(DEADLINE_BOOT, bootCount(context));
    }

    private static long remainingDelay(Context context, SharedPreferences preferences) {
        return CallTranscriptAutoPolicy.remainingDelay(System.currentTimeMillis(),
                preferences.getLong(NOT_BEFORE, 0L), SystemClock.elapsedRealtime(),
                preferences.getLong(NOT_BEFORE_ELAPSED, 0L), bootCount(context),
                preferences.getInt(DEADLINE_BOOT, -1));
    }

    private static int bootCount(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    private static void cancelScheduled(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }

    private static long generation(Context context) { return prefs(context).getLong(GENERATION, 0L); }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @SuppressWarnings("deprecation") // This API intentionally supplies all-device call state.
    private static int aggregateState(Context context) {
        try {
            TelephonyManager manager = context.getSystemService(TelephonyManager.class);
            return manager == null ? CallTranscriptAutoPolicy.UNKNOWN : manager.getCallState();
        } catch (RuntimeException unavailable) {
            return CallTranscriptAutoPolicy.UNKNOWN;
        }
    }
}
