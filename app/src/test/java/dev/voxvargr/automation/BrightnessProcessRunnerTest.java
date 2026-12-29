package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Real host child processes exercise parent timeout/cancellation/output limits, without su. */
public class BrightnessProcessRunnerTest {
    private static final String NONCE = "0123456789abcdef0123456789abcdef";

    @Test public void finiteStructuredResultIsReadAndChildExits() throws Exception {
        java.lang.Process child = launch("ok");
        JSONObject result = BrightnessProcessRunner.run(child, "request".getBytes(StandardCharsets.UTF_8), NONCE, 5000, pid -> child.destroy());
        assertEquals("READABLE", result.getString("status"));
        assertTrue(child.waitFor(3, TimeUnit.SECONDS));
    }

    @Test public void timeoutTerminatesKnownHelperAndDoesNotReturnSuccess() throws Exception {
        java.lang.Process child = launch("hang");
        AtomicBoolean terminated = new AtomicBoolean();
        JSONObject result = BrightnessProcessRunner.run(child, new byte[0], NONCE, 2000, pid -> { terminated.set(pid > 1); child.destroy(); });
        assertEquals("TIMEOUT", result.getString("status"));
        assertTrue(terminated.get());
        assertTrue(child.waitFor(3, TimeUnit.SECONDS));
    }

    @Test public void interruptCancelsHelperAndPreservesInterruptFlag() throws Exception {
        java.lang.Process child = launch("hang");
        AtomicReference<JSONObject> result = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread parent = new Thread(() -> {
            result.set(BrightnessProcessRunner.run(child, new byte[0], NONCE, 10000, pid -> child.destroy()));
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        parent.start(); Thread.sleep(1000); parent.interrupt(); parent.join(4000);
        assertFalse(parent.isAlive()); assertTrue(interrupted.get());
        assertEquals("TIMEOUT", result.get().getString("status"));
        assertTrue(child.waitFor(3, TimeUnit.SECONDS));
    }

    @Test public void oversizedOutputIsRejectedAndHelperIsTerminated() throws Exception {
        java.lang.Process child = launch("huge");
        AtomicBoolean terminated = new AtomicBoolean();
        JSONObject result = BrightnessProcessRunner.run(child, new byte[0], NONCE, 5000, pid -> { terminated.set(true); child.destroy(); });
        assertEquals("ERROR", result.getString("status"));
        assertTrue(terminated.get()); assertTrue(child.waitFor(3, TimeUnit.SECONDS));
    }

    @Test public void mismatchedNonceAndNonzeroExitCannotClaimSuccess() throws Exception {
        for (String mode : new String[]{"wrong-nonce", "exit-error"}) {
            java.lang.Process child = launch(mode);
            JSONObject result = BrightnessProcessRunner.run(child, new byte[0], NONCE, 5000, pid -> child.destroy());
            assertNotEquals("READABLE", result.getString("status"));
        }
    }

    private static java.lang.Process launch(String mode) throws Exception {
        String java = new File(System.getProperty("java.home"), "bin/java.exe").isFile()
                ? new File(System.getProperty("java.home"), "bin/java.exe").getAbsolutePath()
                : new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
        String classpath = new File(Fixture.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getAbsolutePath();
        return new ProcessBuilder(java, "-cp", classpath, Fixture.class.getName(), NONCE, mode).redirectErrorStream(true).start();
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            String nonce = args[0], mode = args[1];
            Class<?> handles = Class.forName("java.lang.ProcessHandle");
            Object current = handles.getMethod("current").invoke(null);
            long pid = (Long) handles.getMethod("pid").invoke(current);
            System.out.println("VOX_BRIGHTNESS_PID:" + nonce + ":" + pid); System.out.flush();
            System.in.readAllBytes();
            if (mode.equals("hang")) { Thread.sleep(20000); return; }
            if (mode.equals("huge")) { for (int i = 0; i < 300; i++) System.out.print("x".repeat(4096)); System.out.flush(); Thread.sleep(20000); return; }
            System.out.println("VOX_BRIGHTNESS_RESULT:" + (mode.equals("wrong-nonce") ? "incorrect" : nonce) + ":{\"protocol\":1,\"status\":\"READABLE\"}");
            System.out.flush();
            if (mode.equals("exit-error")) System.exit(3);
        }
    }
}
