package dev.voxvargr.automation;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public final class TailscaleUpdatePolicyTest {
    @Test public void numericComparisonHandlesDigitBoundaries() {
        assertTrue(TailscaleUpdatePolicy.compare("1.104.10", "v1.104.2") > 0);
        assertTrue(TailscaleUpdatePolicy.compare("1.106.0", "1.104.999") > 0);
        assertEquals(0, TailscaleUpdatePolicy.compare("v1.104.2", "1.104.2"));
        assertTrue(TailscaleUpdatePolicy.compare("2.0.0", "1.999.999") > 0);
    }

    @Test public void malformedOrPrereleaseVersionsFailClosed() {
        for (String value : new String[]{"", "1.104", "1.104.4-rc1", "1.104.4+dirty", " 1.104.4",
                "1.104.4\n", "01.104.4", "1.-104.4", "1.9999999999.0", "1.104.4/../x"}) {
            assertEquals(value, "", TailscaleUpdatePolicy.normalize(value));
        }
        assertEquals("", TailscaleUpdatePolicy.normalize(null));
    }

    @Test public void onlyEvenMinorStableReleasesAreAccepted() throws Exception {
        assertEquals("1.104.4", TailscaleUpdatePolicy.stableRelease("{\"Version\":\"1.104.4\"}"));
        assertFalse(TailscaleUpdatePolicy.isStable("1.105.0"));
        for (String json : new String[]{"{}", "{\"Version\":104}", "{\"Version\":\"1.105.0\"}",
                "{\"Version\":\"1.104.4-rc1\"}", "not json"}) {
            try { TailscaleUpdatePolicy.stableRelease(json); fail(json); } catch (Exception expected) { }
        }
    }

    @Test public void coreVersionDoesNotUsePlatformPackageVersion() throws Exception {
        assertEquals("1.104.4", TailscaleUpdatePolicy.stableRelease(
                "{\"Version\":\"1.104.4\",\"APKsVersion\":\"1.104.99\",\"ContainersVersion\":\"1.104.2\"}"));
    }

    @Test public void equalOlderAndAlreadyAnnouncedReleasesStayQuiet() {
        assertFalse(TailscaleUpdatePolicy.shouldNotify("1.104.2", "1.104.2", ""));
        assertFalse(TailscaleUpdatePolicy.shouldNotify("1.104.4", "1.104.2", ""));
        assertFalse(TailscaleUpdatePolicy.shouldNotify("1.104.2", "1.104.4", "1.104.4"));
        assertFalse(TailscaleUpdatePolicy.shouldNotify("1.104.2", "1.104.4", "1.106.0"));
        assertFalse(TailscaleUpdatePolicy.shouldNotify("1.104.2", "1.105.0", ""));
        assertFalse(TailscaleUpdatePolicy.shouldNotify("unknown", "1.104.4", ""));
    }

    @Test public void aNewerStableReleaseGetsOneNewNotice() {
        assertTrue(TailscaleUpdatePolicy.shouldNotify("v1.104.2", "1.104.4", ""));
        assertTrue(TailscaleUpdatePolicy.shouldNotify("1.104.2", "1.106.0", "1.104.4"));
    }

    @Test public void dailyGateIncludesFailedAttemptsAndAllowsExactlyTheBoundary() {
        long last = 1_000_000;
        assertFalse(TailscaleUpdatePolicy.due(last, last));
        assertFalse(TailscaleUpdatePolicy.due(last + TailscaleUpdatePolicy.DAY_MS - 1, last));
        assertTrue(TailscaleUpdatePolicy.due(last + TailscaleUpdatePolicy.DAY_MS, last));
        assertTrue(TailscaleUpdatePolicy.due(last + 4 * TailscaleUpdatePolicy.DAY_MS, last));
    }

    @Test public void firstAttemptAndBackwardsClockCorrectionDoNotWaitIndefinitely() {
        assertTrue(TailscaleUpdatePolicy.due(1_000_000, 0));
        assertTrue(TailscaleUpdatePolicy.due(900_000, 1_000_000));
        assertEquals(60_000, TailscaleUpdatePolicy.nextDelay(900_000, 1_000_000));
        assertEquals(TailscaleUpdatePolicy.DAY_MS - 1000, TailscaleUpdatePolicy.nextDelay(1_001_000, 1_000_000));
    }

    @Test public void boundedMetadataAllowsTheLimitAndRejectsOneMoreByte() throws Exception {
        byte[] exact = new byte[TailscaleUpdatePolicy.MAX_RESPONSE_BYTES];
        assertEquals(exact.length, TailscaleUpdatePolicy.readLimited(new ByteArrayInputStream(exact)).length());
        try {
            TailscaleUpdatePolicy.readLimited(new ByteArrayInputStream(new byte[exact.length + 1]));
            fail("Oversized metadata must be rejected");
        } catch (IOException expected) { }
        assertEquals("{\"Version\":\"1.104.4\"}", TailscaleUpdatePolicy.readLimited(new ByteArrayInputStream(
                "{\"Version\":\"1.104.4\"}".getBytes(StandardCharsets.UTF_8))));
    }
}
