package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Notification intents identify a request; current private storage alone authorizes approval. */
public final class PairingApprovalActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String requestId;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestId = getIntent().getStringExtra("requestId");
        worker.execute(() -> {
            JSONObject pending = Forwarding.get(this).pendingPair();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (pending == null || requestId == null || !requestId.equals(pending.optString("requestId"))) {
                    new AlertDialog.Builder(this).setMessage("This pairing request expired or was replaced.")
                            .setPositiveButton("Close", (dialog, which) -> finish())
                            .setOnCancelListener(dialog -> finish()).show();
                    return;
                }
                String peerName = pending.optString("peerName", pending.optString("senderName", "Vox device"));
                String remoteRole = pending.optString("remoteRole", "sender");
                String localRole = pending.optString("localRole", "receiver");
                new AlertDialog.Builder(this).setTitle("Pair this Vox device?")
                        .setMessage("Verified Tailscale device:\n" + peerName + "\n" + pending.optString("peerId")
                                + "\n\nOther device: " + remoteRole + "\nThis device: " + localRole
                                + "\n\nApprove only if this is the device you selected. Any previous notification pairing will be replaced.")
                        .setPositiveButton("Approve", (dialog, which) -> decide(true))
                        .setNegativeButton("Reject", (dialog, which) -> decide(false))
                        .setNeutralButton("Later", (dialog, which) -> finish())
                        .setOnCancelListener(dialog -> finish()).show();
            });
        });
    }

    private void decide(boolean approve) {
        worker.execute(() -> {
            String message;
            try {
                Forwarding forwarding = Forwarding.get(this);
                if (approve) forwarding.approvePair(requestId);
                else forwarding.rejectPair(requestId);
                ForwardRuntime.get(this).reconcile();
                message = approve ? "Approved. The requesting device finishes pairing automatically." : "Pairing rejected.";
            } catch (Exception unavailable) {
                message = "This pairing request is no longer available. Open Vox and request pairing again.";
            }
            final String result = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this).setMessage(result)
                        .setPositiveButton("Close", (dialog, which) -> finish())
                        .setOnCancelListener(dialog -> finish()).show();
            });
        });
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
