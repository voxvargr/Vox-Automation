package dev.voxvargr.automation;

import org.junit.Test;
import org.json.JSONObject;
import static org.junit.Assert.*;
import static dev.voxvargr.automation.PhonePlusHealth.*;
import dev.voxvargr.automation.PhonePlusHealth.Module;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.*;

public class PhonePlusHealthTest {
    private static final String FIELDS = """
            module=OK
            meta=OVERLAY_FS_X
            image=YES
            payload=YES
            live=YES
            init=YES
            dialer=PHONE_PLUS
            screening=PHONE_PLUS
            """;

    private static String helper(int mask) {
        StringBuilder s = new StringBuilder("- 2/2 system apps verified\n  [OK] Phone+ has the Transcriber binding permission\n");
        for (int i = 0; i < GRANTS.length; i++)
            s.append((mask & (1 << i)) != 0 ? "  [missing or unconfirmed] " : "  [OK] ").append(GRANTS[i]).append('\n');
        s.append("- ").append(3 - Integer.bitCount(mask)).append("/3 call audio grants verified\n");
        return s + (mask == 0 ? "- Phone+ > Settings > Call screening > Setup. Check the microphone row even if Setup says ready.\nchecked=0\n"
                : "! Incomplete permissions. Keep Google Phone available.\nchecked=1\n") + "done=1\n";
    }

    private static PhonePlusHealth read(int mask, String output) {
        PhonePlusHealth h = new PhonePlusHealth();
        h.phone = h.transcriber = App.EXACT;
        h.compatible = true;
        h.binding = h.mic = h.phoneMic = Check.YES;
        h.missing = mask;
        PhonePlusRoot.parse(h, new RootShell.ShellResult(true, 0, output));
        return h;
    }

    private static PhonePlusHealth sample(int mask) { return read(mask, FIELDS + helper(mask)); }

    @Test public void healthyDoesNotRunActionOrGuessFromReminder() {
        PhonePlusHealth h = sample(0);
        assertEquals("", h.issue());
        assertTrue(h.grantsVerified());
        assertFalse(h.retry());
        assertFalse(h.canRepair());
        assertTrue(h.report().contains("3/3"));
        h.mic = Check.NO;
        assertTrue(h.issue().contains("Microphone"));
        assertFalse(h.canRepair());
    }

    @Test public void allSevenGrantCombinationsRequireIndependentAgreement() {
        for (int i = 1; i <= 7; i++) {
            PhonePlusHealth h = sample(i);
            assertTrue(h.canRepair());
            assertFalse(h.grantsVerified());
            h.missing ^= 1;
            assertFalse(h.canRepair());
        }
    }

    @Test public void rejectPartialContradictoryAndDuplicateEvidence() {
        String valid = FIELDS + helper(1);
        for (String s : new String[]{valid.replace("done=1", ""), valid.replace("2/3", "3/3"),
                valid.replace("checked=1", "checked=0"), valid.replace("  [OK] Phone+", "Phone+"),
                valid.replace("2/2", "1/2"), "module=CHANGED\n" + valid,
                valid.replace("dialer=PHONE_PLUS", "dialer=Permission denied")})
            assertFalse(read(1, s).canRepair());
    }

    @Test public void deniedOrAbsentRootAndRedaction() {
        for (String message : new String[]{"Permission denied", "Unable to start su: missing", "Timed out.", "wrong_user"}) {
            PhonePlusHealth h = new PhonePlusHealth();
            PhonePlusRoot.parse(h, new RootShell.ShellResult(false, -1, message));
            assertNotEquals(Root.OK, h.root);
            assertEquals(Role.UNKNOWN, h.dialer);
            assertFalse(h.canRepair());
        }
        PhonePlusHealth h = read(1, "personal-unrelated-output\n" + FIELDS + helper(1));
        assertFalse(h.report().contains("personal-unrelated-output"));
        assertFalse(h.report().contains(PHONE_HASH));
    }

    @Test public void noGuessesAboutDefaults() {
        for (Role role : Role.values()) {
            if (role == Role.PHONE_PLUS) continue;
            PhonePlusHealth h = sample(3);
            h.screening = role;
            assertFalse(h.canRepair());
            h = sample(3);
            h.dialer = role;
            assertFalse(h.canRepair());
        }
        PhonePlusHealth h = read(0, FIELDS.replace("screening=PHONE_PLUS", "screening=UNKNOWN") + helper(0));
        assertTrue(h.report().contains("unknown or restricted"));
        assertFalse(h.report().contains("unassigned"));
    }

    @Test public void packageIdentityAndIntentionalDisableBlockRepair() {
        for (App app : App.values()) {
            if (app == App.EXACT) continue;
            PhonePlusHealth h = sample(1);
            h.phone = app;
            assertFalse(h.canRepair());
            if (app == App.DISABLED) assertFalse(h.retry());
            h = sample(1);
            h.transcriber = app;
            assertFalse(h.canRepair());
            if (app == App.ABSENT) assertTrue(h.retry());
        }
    }

    @Test public void modulePendingDisabledOrChangedCannotActivate() {
        for (Module module : Module.values()) {
            if (module == Module.OK) continue;
            PhonePlusHealth h = sample(1);
            h.module = module;
            assertFalse(h.canRepair());
            assertFalse(h.issue().isEmpty());
            if (module != Module.MISSING) assertFalse(h.retry());
        }
    }

    @Test public void metamoduleAndNamespaceSignalsAreSeparate() {
        PhonePlusHealth h = sample(1);
        h.image = Check.NO;
        assertFalse(h.canRepair());
        assertTrue(h.retry());
        assertTrue(h.report().contains("does not prove image loss"));
        h.meta = Meta.OTHER;
        assertTrue(h.canRepair());
        for (Meta m : new Meta[]{Meta.DISABLED, Meta.MISSING, Meta.UNKNOWN, Meta.PENDING}) {
            h.meta = m;
            assertFalse(h.canRepair());
        }
        h = sample(1);
        h.initLive = Check.NO;
        assertTrue(h.differentViews());
        assertFalse(h.canRepair());
        assertTrue(h.issue().contains("disagree"));
    }

    @Test public void intactButNotMountedDelaysWarning() {
        PhonePlusHealth h = sample(0);
        h.phone = h.transcriber = App.ABSENT;
        h.live = h.initLive = Check.NO;
        assertTrue(h.retry());
        assertTrue(h.issue().contains("not live"));
        assertFalse(h.canRepair());
        assertFalse(sample(0).retry());
    }

    @Test public void bindingArchitectureAndProviderAreIndependent() {
        PhonePlusHealth h = sample(2);
        h.compatible = false;
        assertFalse(h.canRepair());
        h.compatible = true;
        h.binding = Check.UNKNOWN;
        assertFalse(h.canRepair());
        h.binding = Check.YES;
        h.ai = Provider.MISSING;
        assertTrue(h.canRepair());
        assertTrue(h.report().contains("Separate +PLUS AI"));
    }

    @Test public void coalescesBootAndResumeAndBoundsAttempts() {
        assertFalse(PhonePlusMonitor.due(7, 7, 9001, 9000, true));
        assertFalse(PhonePlusMonitor.due(7, 7, 9001, 9000, false));
        assertTrue(PhonePlusMonitor.due(8, 7, 1000, 9000, true));
        assertTrue(PhonePlusMonitor.due(7, 7, 22000000, 1000, false));
        assertArrayEquals(new long[]{45000,120000,360000}, PhonePlusMonitor.DELAYS);
        assertTrue(PhonePlusMonitor.eligible(8, 7, true, sample(1)));
        assertFalse(PhonePlusMonitor.eligible(8, 8, true, sample(1)));
        assertFalse(PhonePlusMonitor.eligible(8, 7, false, sample(1)));
        assertFalse(PhonePlusMonitor.eligible(-1, 7, true, sample(1)));
        assertFalse(PhonePlusMonitor.eligible(8, 7, true, sample(0)));
    }

    @Test public void rootCommandsNeverOperateOnTheRootStackOrProvider() {
        String check = PhonePlusRoot.command(false);
        assertFalse(check.contains("run_helper activate"));
        assertTrue(check.contains("run_helper check"));
        assertTrue(check.contains("2>&1) || { echo UNKNOWN"));
        String action = PhonePlusRoot.command(true);
        assertTrue(action.contains("run_helper activate"));
        for (String forbidden : new String[]{"pm grant", "pm uninstall", "pm clear", "revoke", "reboot", "rm ",
                "mount -", "app.plusos.ai", "add-role-holder", "logcat", "modules/*", "mount-result.json"})
            assertFalse(forbidden, action.contains(forbidden));
    }

    @Test public void missingAndRepackedInstallersRefused() throws Exception {
        File cache = Files.createTempDirectory("phoneplus").toFile();
        File file = new File(cache, "repacked.zip");
        try {
            assertNull(PhonePlusInstaller.find(cache));
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("module.prop"));
                zip.write(("id=" + MODULE + "\nversion=0.2.0\nversionCode=3\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            assertFalse(PhonePlusInstaller.exact(file));
            assertThrows(IOException.class, () -> FlashModules.inspect(file));
            assertNull(PhonePlusInstaller.find(cache));
            assertFalse(PhonePlusInstaller.known(new JSONObject().put("id", "unrelated")
                    .put("version", "0.2.0").put("versionCode", "3")));
        } finally {
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(cache.toPath());
        }
    }
}
