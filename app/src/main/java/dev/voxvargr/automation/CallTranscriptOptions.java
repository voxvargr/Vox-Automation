package dev.voxvargr.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/** Optional filters and private, durable, one-shot transcript outcome notices. */
final class CallTranscriptOptions {
    static final String IGNORE_SHORT = "ignore_short";
    static final String NOTIFY_COMPLETE = "notify_complete";
    static final String NOTIFY_FAILURE = "notify_failure";
    private static final String CHANNEL = "vox_call_transcript_results";

    private CallTranscriptOptions() { }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("call_transcripts", Context.MODE_PRIVATE);
    }

    static boolean ignoreShort(Context context) { return prefs(context).getBoolean(IGNORE_SHORT, false); }

    static void initializeOutcomes(CallTranscriptStore store, JSONObject journal) throws Exception {
        if (journal.optBoolean("outcomes_initialized")) return;
        JSONArray rows = journal.getJSONArray("jobs");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String state = row.optString("state");
            if ("saved".equals(state) || "saved_ack_pending".equals(state)) {
                row.put("outcome_consumed", "complete");
            } else if ("worker_failed".equals(state) || "conflict".equals(state)) {
                row.put("outcome_consumed", "failure");
            }
        }
        journal.put("outcomes_initialized", true);
        store.saveJournal(journal);
    }

    static void deliverOutcomes(Context context, CallTranscriptStore store,
                                JSONObject journal, String tree) throws Exception {
        JSONArray rows = journal.getJSONArray("jobs");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !tree.equals(row.optString("tree_uri"))) continue;
            String state = row.optString("state");
            boolean success = "saved".equals(state) || "saved_ack_pending".equals(state);
            boolean failure = "worker_failed".equals(state) || "conflict".equals(state);
            if (!success && !failure) continue;
            String outcome = success ? "complete" : "failure";
            if (outcome.equals(row.optString("outcome_consumed"))) continue;
            // Consume before posting: a crash must not repeat a private call notice.
            row.put("outcome_consumed", outcome);
            store.saveJournal(journal);
            if (prefs(context).getBoolean(success ? NOTIFY_COMPLETE : NOTIFY_FAILURE, false)) {
                post(context, success, row.optString("source_id", row.optString("uri")));
            }
        }
    }

    private static void post(Context context, boolean success, String identity) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    "Call transcript results", NotificationManager.IMPORTANCE_DEFAULT));
            Intent intent = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent open = PendingIntent.getActivity(context, 7405, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification notice = NotificationIcons.apply(new Notification.Builder(context, CHANNEL), true)
                    .setContentTitle(success ? "Call transcript ready" : "Call transcript needs attention")
                    .setContentText(success ? "Verified transcript saved beside its recording."
                            : "Open Call transcripts in Vox to review the failed or conflicting recording.")
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setAutoCancel(true).build();
            manager.notify("vox-call-" + identity, 7405, notice);
            BatteryDiagnostics.notification("notify", 7405, "vox-call-" + identity,
                    "CallTranscriptOptions", success ? "transcript_complete" : "transcript_failure", "unknown");
        } catch (RuntimeException unavailable) {
            // Android notification permission/channel settings remain authoritative.
        }
    }
}
