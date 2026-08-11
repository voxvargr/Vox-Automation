package dev.voxvargr.automation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class RootShell {
    private static final int MAX_OUTPUT_CHARS = 32000;
    private static final String[] SU_CANDIDATES = {
            "su",
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/vendor/bin/su"
    };

    ShellResult run(String command, long timeoutMs) {
        StringBuilder output = new StringBuilder();
        AtomicInteger exitCode = new AtomicInteger(Integer.MIN_VALUE);
        CountDownLatch done = new CountDownLatch(1);
        Process process;

        try {
            process = startSuProcess(command);
        } catch (IOException e) {
            return ShellResult.failure("Unable to start su: " + e.getMessage());
        }

        Thread worker = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (output.length() < MAX_OUTPUT_CHARS) {
                        output.append(line).append('\n');
                    }
                }
                exitCode.set(process.waitFor());
            } catch (IOException e) {
                output.append("I/O error: ").append(e.getMessage()).append('\n');
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                output.append("Interrupted.\n");
            } finally {
                done.countDown();
            }
        }, "vox-root-shell");
        worker.start();

        try {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                process.destroy();
                return new ShellResult(false, -1, output.append("Timed out.\n").toString());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroy();
            return new ShellResult(false, -1, output.append("Interrupted.\n").toString());
        }

        int code = exitCode.get();
        return new ShellResult(code == 0, code, output.toString());
    }

    boolean isAvailable() {
        ShellResult result = run("id", 3000);
        return result.success && result.output.contains("uid=0");
    }

    static String quote(String value) {
        if (value == null || value.length() == 0) {
            return "''";
        }
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private Process startSuProcess(String command) throws IOException {
        IOException lastError = null;
        StringBuilder failures = new StringBuilder();
        for (String suPath : SU_CANDIDATES) {
            try {
                return new ProcessBuilder(suPath, "-c", command)
                        .redirectErrorStream(true)
                        .start();
            } catch (IOException e) {
                lastError = e;
                if (failures.length() > 0) {
                    failures.append("; ");
                }
                failures.append(suPath).append(": ").append(e.getMessage());
            }
        }
        throw new IOException(failures.toString(), lastError);
    }

    static final class ShellResult {
        final boolean success;
        final int exitCode;
        final String output;

        ShellResult(boolean success, int exitCode, String output) {
            this.success = success;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }

        static ShellResult failure(String message) {
            return new ShellResult(false, -1, message == null ? "" : message);
        }
    }
}
