package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Shared setup stays beside the everyday controls; network work is finite and off the UI thread. */
final class DesktopConnectionPanel {
    private final Activity activity;
    private final LinearLayout root;
    private final TextView status;
    private final DesktopConnection desktop;

    DesktopConnectionPanel(Activity activity) {
        this.activity = activity;
        desktop = new DesktopConnection(activity);
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(12, 12, 12, 12);
        TextView title = label("Tailscale desktop", 18);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);
        status = label("", 13); root.addView(status);
        root.addView(button("Tailscale sign in / status", () -> login(activity)));
        root.addView(button("Choose Tailscale desktop", () -> chooseDesktop(activity, this::refresh)));
        root.addView(label("Choose the PC running the Vox AI Chat helper; no connection file or token is needed. Call transcription now stays in Phone+ on the phone.", 12));
        refresh();
    }

    LinearLayout view() { return root; }
    void refresh() {
        try {
            DesktopConnection.Selection value = desktop.selected();
            status.setText((value == null ? "Desktop: not selected" : "Desktop: " + value.name)
                    + "\n" + ForwardRuntime.get(activity).status());
        } catch (Exception failure) { status.setText("Desktop selection unavailable. Choose the desktop again."); }
    }

    static void chooseDesktop(Activity activity, Runnable changed) {
        ForwardRuntime runtime = ForwardRuntime.get(activity);
        runtime.setup();
        background(activity, () -> {
            JSONObject response = new JSONObject(runtime.command("{\"op\":\"peers\"}"));
            JSONArray peers = response.optJSONArray("peers");
            ArrayList<JSONObject> choices = new ArrayList<>();
            String self = runtime.nodeStatus().optString("nodeId");
            if (peers != null) for (int i = 0; i < peers.length(); i++) {
                JSONObject peer = peers.optJSONObject(i);
                if (peer == null) continue;
                String id = peer.optString("id", peer.optString("nodeId"));
                if (id.equals(self) || !id.matches("[A-Za-z0-9_-]{1,128}")) continue;
                choices.add(peer);
            }
            choices.sort((a, b) -> {
                int online = Boolean.compare(b.optBoolean("online"), a.optBoolean("online"));
                return online == 0 ? a.optString("name").compareToIgnoreCase(b.optString("name")) : online;
            });
            ArrayList<String> labels = new ArrayList<>();
            for (JSONObject peer : choices) labels.add(peer.optString("name", peer.optString("id"))
                    + "\n" + (peer.optBoolean("online") ? "Online" : "Offline / unknown"));
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (choices.isEmpty()) { message(activity, "No visible Tailscale devices. Sign in, then refresh."); return; }
                new AlertDialog.Builder(activity).setTitle("Choose Tailscale desktop")
                        .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                            JSONObject peer = choices.get(index);
                            background(activity, () -> {
                                AiChatManager.get(activity).selectDesktop(
                                        peer.optString("id", peer.optString("nodeId")),
                                        peer.optString("name", peer.optString("hostName")));
                                activity.runOnUiThread(() -> {
                                    changed.run();
                                    message(activity, "Desktop selected for AI Chat.");
                                });
                            });
                        }).setNeutralButton("Refresh", (dialog, which) -> chooseDesktop(activity, changed))
                        .setNegativeButton("Cancel", null).show();
            });
        });
    }

    static void login(Activity activity) {
        ForwardRuntime runtime = ForwardRuntime.get(activity);
        runtime.setup();
        background(activity, () -> {
            runtime.command("{\"op\":\"login\"}");
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity).setTitle("Tailscale sign-in")
                        .setMessage(runtime.status() + "\n\nComplete the sign-in page to authorize this Vox device in your private tailnet.")
                        .setPositiveButton("Open sign-in page", (dialog, which) -> {
                            String url = runtime.authUrl();
                            if (url.isEmpty()) { message(activity, runtime.ready() ? "Already connected." : "Sign-in page is not ready. Refresh status in a moment."); return; }
                            Uri uri = Uri.parse(url);
                            if (!"https".equals(uri.getScheme())) { message(activity, "Invalid sign-in URL."); return; }
                            try { activity.startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
                            catch (RuntimeException failure) { message(activity, "No browser is available for Tailscale sign-in."); }
                        }).setNeutralButton("Refresh status", (dialog, which) -> login(activity))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private interface Work { void run() throws Exception; }
    private static void background(Activity activity, Work work) {
        new Thread(() -> {
            try { work.run(); }
            catch (Exception failure) { activity.runOnUiThread(() -> message(activity,
                    failure.getMessage() == null ? "Desktop setup unavailable. Try again when connected." : failure.getMessage())); }
        }, "vox-desktop-setup").start();
    }
    private static void message(Activity activity, String value) { Toast.makeText(activity, value, Toast.LENGTH_LONG).show(); }
    private TextView label(String value, int size) {
        TextView view = new TextView(activity); view.setText(value); view.setTextSize(size);
        view.setTextColor(Color.rgb(231, 237, 241)); view.setPadding(8, 6, 8, 6); return view;
    }
    private Button button(String value, Runnable action) {
        Button view = new Button(activity); view.setAllCaps(false); view.setText(value);
        view.setOnClickListener(v -> action.run()); return view;
    }
}
