package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.Assert.*;

/** Reconciliation tests with isolated preferences and no actual global DNS/root writes. */
@RunWith(AndroidJUnit4.class)
public final class VpnPrivateDnsControllerTest {
    private Context context;
    private SharedPreferences prefs;
    private final AtomicInteger writes = new AtomicInteger();
    private final AtomicReference<String> liveMode = new AtomicReference<>("hostname");
    private final Function<String, RootShell.ShellResult> writer = target -> {
        writes.incrementAndGet();
        liveMode.set(target);
        return new RootShell.ShellResult(true, 0, "");
    };

    @Before public void setup() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences("vpn_dns_battery_fixture", mode);
            }
        };
        prefs = AutomationPrefs.get(context);
        assertTrue(prefs.edit().clear().commit());
    }

    @After public void cleanup() {
        if (prefs != null) assertTrue(prefs.edit().clear().commit());
    }

    @Test public void healthyChecksAvoidRootAndRepeatedLogWrites() {
        for (int i = 0; i < 100; i++) {
            assertTrue(apply("hostname", false).success);
        }
        assertEquals(0, writes.get());
        assertFalse(prefs.contains(AutomationPrefs.LOG_HISTORY));
        assertFalse(prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false));
    }

    @Test public void alreadyOffStillEstablishesManagedOwnership() {
        liveMode.set("off");
        assertTrue(apply("off", true).success);
        assertTrue(prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false));
        assertEquals(0, writes.get());
    }

    @Test public void restoreAlreadyAppliedClearsManagedOwnership() {
        prefs.edit().putBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, true).apply();
        assertTrue(apply("hostname", false).success);
        assertFalse(prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, true));
        assertEquals(0, writes.get());
    }

    @Test public void changedLiveSettingIsRepairedWithoutUsingCachedSuccess() {
        assertTrue(apply("off", true).success);
        assertEquals(1, writes.get());
        assertTrue(apply("off", true).success);
        assertEquals(1, writes.get());
        liveMode.set("hostname"); // Another app/user changed it after the successful check.
        assertTrue(apply("off", true).success);
        assertEquals(2, writes.get());
        assertEquals("off", liveMode.get());
    }

    @Test public void unknownOrDeniedLiveReadFallsBackToRoot() {
        liveMode.set(null);
        assertTrue(apply("hostname", false).success);
        assertEquals(1, writes.get());
        assertTrue(VpnPrivateDnsController.setPrivateDnsMode(context, "off", true, "fixture",
                () -> { throw new SecurityException("fixture denied"); }, writer).success);
        assertEquals(2, writes.get());
    }

    @Test public void failedRootDoesNotClaimOwnershipAndNextCheckRetries() {
        Function<String, RootShell.ShellResult> denied = target -> {
            writes.incrementAndGet();
            return new RootShell.ShellResult(false, 1, "fixture root denied");
        };
        assertFalse(VpnPrivateDnsController.setPrivateDnsMode(context, "off", true, "fixture",
                liveMode::get, denied).success);
        assertFalse(prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false));
        assertTrue(apply("off", true).success);
        assertEquals(2, writes.get());
        assertTrue(prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false));
    }

    private VpnPrivateDnsController.Result apply(String mode, boolean managed) {
        return VpnPrivateDnsController.setPrivateDnsMode(context, mode, managed, "fixture",
                liveMode::get, writer);
    }
}
