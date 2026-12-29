package dev.voxvargr.automation;

import android.os.Process;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** DEX entry point in the installed base APK, called only for a finite root request. */
public final class BrightnessHelper {
    private BrightnessHelper() { }
    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("[a-f0-9]{32}")) return;
        String nonce = args[0];
        System.out.println("VOX_BRIGHTNESS_PID:" + nonce + ":" + Process.myPid()); System.out.flush();
        Thread deadline = new Thread(() -> {
            try { Thread.sleep(25000); Runtime.getRuntime().halt(124); }
            catch (InterruptedException finished) { Thread.currentThread().interrupt(); }
        }, "vox-brightness-deadline");
        deadline.setDaemon(true); deadline.start();
        JSONObject response;
        try {
            byte[] bytes = BrightnessProvenance.readBounded(System.in, 512 * 1024);
            JSONObject request = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            if (!request.has("_lockPath") && request.optString("op").equals("PROBE")) {
                response = new NativeBrightnessBackend().execute(request);
            } else {
                if (Process.myUid() != 0) throw new SecurityException("Root helper required");
                int user = request.getInt("userId"), appUid = request.getInt("_appUid");
                java.io.File file = new java.io.File(request.getString("_lockPath"));
                java.io.File expected = new java.io.File("/data/user/" + user + "/dev.voxvargr.automation/no_backup/brightness-root.lock");
                if (appUid < 10000 || appUid / 100000 != user || !file.getCanonicalPath().equals(expected.getCanonicalPath())
                        || !file.isFile() || android.system.Os.stat(file.getAbsolutePath()).st_uid != appUid)
                    throw new SecurityException("Unexpected private brightness lock identity");
                // A surviving old helper finishes (or reaches its deadline) before a new app
                // process can reconcile its journal and consider another write.
                try (java.io.RandomAccessFile lockFile = new java.io.RandomAccessFile(file, "rw");
                     java.nio.channels.FileLock ignored = lockFile.getChannel().lock()) {
                    response = new NativeBrightnessBackend().execute(request);
                }
            }
            if (response.toString().length() > 900000) throw new IllegalArgumentException("Brightness response exceeds limit");
        } catch (SecurityException denied) {
            response = RootBrightnessTransport.failure("ROOT_DENIED", "Root identity or private operation-lock access was denied");
        } catch (Throwable failure) {
            response = new JSONObject();
            try { response.put("protocol", 1).put("status", "ERROR").put("message", "Invalid or oversized brightness helper request"); }
            catch (Exception ignored) { }
        }
        System.out.println("VOX_BRIGHTNESS_RESULT:" + nonce + ":" + response); System.out.flush();
        deadline.interrupt();
        System.exit(0);
    }
}
