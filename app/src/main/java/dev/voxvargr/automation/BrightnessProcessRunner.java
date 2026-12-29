package dev.voxvargr.automation;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finite structured subprocess IO, separate from Android/root discovery so failures are testable. */
final class BrightnessProcessRunner {
    interface Terminate { void helper(int pid); }
    private BrightnessProcessRunner() { }

    static JSONObject run(java.lang.Process running, byte[] bytes, String nonce, long deadlineMs, Terminate terminate) {
        AtomicInteger helperPid = new AtomicInteger(-1);
        AtomicBoolean transportFailure = new AtomicBoolean();
        AtomicReference<JSONObject> result = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        try {
            if (bytes.length > 512 * 1024 || !nonce.matches("[a-f0-9]{32}") || deadlineMs < 1 || deadlineMs > 30000)
                throw new IllegalArgumentException("Invalid finite process contract");
            Thread io = new Thread(() -> {
                try {
                    Thread inputWriter = new Thread(() -> {
                        try { running.getOutputStream().write(bytes); running.getOutputStream().close(); }
                        catch (Exception failed) { try { running.getOutputStream().close(); } catch (Exception ignored) { } }
                    }, "vox-brightness-root-input");
                    inputWriter.setDaemon(true); inputWriter.start();
                    ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[4096];
                    Pattern pidPattern = Pattern.compile("VOX_BRIGHTNESS_PID:" + nonce + ":([0-9]+)\\r?\\n");
                    try (InputStream stream = running.getInputStream()) {
                        int count;
                        while ((count = stream.read(buffer)) != -1) {
                            if (out.size() + count > 1024 * 1024) throw new IllegalArgumentException("Brightness output exceeds limit");
                            out.write(buffer, 0, count);
                            if (helperPid.get() < 0) {
                                Matcher match = pidPattern.matcher(out.toString(StandardCharsets.UTF_8.name()));
                                if (match.find()) helperPid.set(Integer.parseInt(match.group(1)));
                            }
                        }
                    }
                    String output = out.toString(StandardCharsets.UTF_8.name());
                    String marker = "VOX_BRIGHTNESS_RESULT:" + nonce + ":";
                    int index = output.indexOf(marker);
                    int exit = running.waitFor();
                    if (index < 0 || exit != 0) {
                        transportFailure.set(true);
                        result.set(RootBrightnessTransport.failure(exit == 124 || exit == 137 ? "TIMEOUT" : "ROOT_DENIED", "Root brightness helper did not return a valid response"));
                    } else {
                        JSONObject parsed = new JSONObject(output.substring(index + marker.length()).trim());
                        if (parsed.getInt("protocol") != 1 || !parsed.has("status")) throw new IllegalArgumentException("Unexpected helper protocol");
                        result.set(parsed);
                    }
                } catch (Throwable error) {
                    transportFailure.set(true); result.set(RootBrightnessTransport.failure("ERROR", "Brightness helper transport failed"));
                } finally { finished.countDown(); }
            }, "vox-brightness-root-io");
            io.setDaemon(true); io.start();
            if (!finished.await(deadlineMs, TimeUnit.MILLISECONDS)) {
                transportFailure.set(true);
                return RootBrightnessTransport.failure("TIMEOUT", "Brightness operation timed out; check status before retrying");
            }
            return result.get() == null ? RootBrightnessTransport.failure("ERROR", "No helper result") : result.get();
        } catch (InterruptedException cancelled) {
            transportFailure.set(true); Thread.currentThread().interrupt();
            return RootBrightnessTransport.failure("TIMEOUT", "Brightness operation cancelled; check status before retrying");
        } catch (Exception failed) {
            transportFailure.set(true); return RootBrightnessTransport.failure("ERROR", "Invalid finite process request");
        } finally {
            if (transportFailure.get() && helperPid.get() > 1) terminate.helper(helperPid.get());
            running.destroy();
        }
    }
}
