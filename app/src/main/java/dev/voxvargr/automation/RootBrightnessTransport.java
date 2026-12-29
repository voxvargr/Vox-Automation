package dev.voxvargr.automation;

import android.content.Context;
import android.os.Process;
import android.os.UserManager;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Uses the existing su conventions, with bounded structured IO and explicit helper cleanup. */
final class RootBrightnessTransport {
    private static final String[] SU = {"su", "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/vendor/bin/su"};
    private static final String ENTRY = "dev.voxvargr.automation.BrightnessHelper";
    private final Context context;
    RootBrightnessTransport(Context context) { this.context = context.getApplicationContext(); }

    JSONObject execute(JSONObject input) {
        if (android.os.Build.VERSION.SDK_INT < 31)
            return failure("UNSUPPORTED", "Native brightness weighting needs a supported Android 12 or newer adapter");
        java.lang.Process child = null;
        String nonce = UUID.randomUUID().toString().replace("-", "");
        try {
            JSONObject request = new JSONObject(input.toString());
            UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
            int userId = Process.myUid() / 100000;
            long serial = users.getSerialNumberForUser(Process.myUserHandle());
            if (serial < 0) return failure("UNSUPPORTED", "The current Android user identity is unavailable");
            // Root identity is used only for privilege; the originating app user is explicit.
            request.put("protocol", 1).put("userId", userId).put("userSerial", serial);
            java.io.File lock = new java.io.File(context.getNoBackupFilesDir(), "brightness-root.lock");
            if (!lock.exists() && !lock.createNewFile()) return failure("ERROR", "Unable to create the private brightness operation lock");
            request.put("_lockPath", lock.getAbsolutePath()).put("_appUid", Process.myUid());
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 512 * 1024) return failure("ERROR", "Brightness request exceeds size limit");
            if (!new java.io.File("/system/bin/timeout").canExecute())
                return failure("UNSUPPORTED", "A finite root timeout command is unavailable");
            String command = "CLASSPATH=" + RootShell.quote(context.getApplicationInfo().sourceDir)
                    + " exec /system/bin/timeout -s KILL 28 /system/bin/app_process /system/bin "
                    + ENTRY + " " + nonce;
            child = start(command);
            return BrightnessProcessRunner.run(child, bytes, nonce, 30000, pid -> stopHelper(pid, nonce));
        } catch (Exception denied) {
            return failure("ROOT_DENIED", "Root access is unavailable for brightness");
        } finally {
            if (child != null) child.destroy();
        }
    }

    private static void stopHelper(int pid, String nonce) {
        // Validate both the exact helper name and per-operation nonce before killing a PID.
        String command = "case \"$(tr '\\000' ' ' < /proc/" + pid + "/cmdline 2>/dev/null)\" in *"
                + ENTRY + "*" + nonce + "*) kill -KILL " + pid + ";; esac";
        boolean interrupted = Thread.interrupted();
        java.lang.Process cleanup = null;
        try {
            cleanup = start(command);
            if (android.os.Build.VERSION.SDK_INT >= 26) cleanup.waitFor(2000, TimeUnit.MILLISECONDS);
        }
        catch (Exception ignored) { }
        finally { if (cleanup != null) cleanup.destroy(); if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static java.lang.Process start(String command) throws Exception {
        Exception last = null;
        for (String su : SU) try { return new ProcessBuilder(su, "-c", command).redirectErrorStream(true).start(); }
        catch (java.io.IOException unavailable) { last = unavailable; }
        throw last == null ? new java.io.IOException("No root transport") : last;
    }
    static JSONObject failure(String status, String message) {
        JSONObject result = new JSONObject();
        try { result.put("protocol", 1).put("status", status).put("message", message); }
        catch (Exception ignored) { }
        return result;
    }
}
