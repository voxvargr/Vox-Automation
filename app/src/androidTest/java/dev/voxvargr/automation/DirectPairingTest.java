package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Real encrypted SQLite and two isolated coordinators; no live tailnet or phone claims. */
@RunWith(AndroidJUnit4.class)
public final class DirectPairingTest {
    private Device sender, receiver;

    private static final class Device implements AutoCloseable {
        final Context context;
        final SharedPreferences prefs;
        final ForwardStore store;
        final Forwarding forwarding;
        final String stable = "synthetic-" + UUID.randomUUID();

        Device(String role) throws Exception {
            Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
            String suffix = "direct-pair-" + UUID.randomUUID();
            File directory = new File(base.getNoBackupFilesDir(), suffix);
            assertTrue(directory.mkdirs());
            context = new ContextWrapper(base) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return directory; }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    return base.getSharedPreferences(name + "-" + suffix, mode);
                }
                @Override public Object getSystemService(String name) {
                    return Context.NOTIFICATION_SERVICE.equals(name) ? null : super.getSystemService(name);
                }
            };
            prefs = AutomationPrefs.get(context);
            assertTrue(prefs.edit().putString(Forwarding.MODE, role).commit());
            store = new ForwardStore(context);
            forwarding = new Forwarding(context, store, () -> { });
            forwarding.onLocalNodeIdentity(stable);
        }

        Forwarding.Transport to(Device target) {
            return new Forwarding.Transport() {
                public boolean ready() { return true; }
                public Forwarding.Reply request(String peer, String path, String authorization,
                                               String body, int timeoutMs) {
                    assertEquals(target.stable, peer);
                    return target.forwarding.receive(stable, "Verified " + stable, path, authorization, body);
                }
            };
        }

        @Override public void close() throws Exception { forwarding.closeForTests(); }
    }

    @Before public void setup() throws Exception {
        sender = new Device("sender");
        receiver = new Device("receiver");
    }

    @After public void finish() throws Exception {
        if (sender != null) sender.close();
        if (receiver != null) receiver.close();
    }

    private void request(Device from, Device target) throws Exception {
        assertEquals(202, from.forwarding.requestPair(target.stable, "Picked device", from.to(target)).status);
        assertTrue(from.forwarding.hasPendingPairRequest());
        assertNotNull(target.forwarding.pendingPair());
    }

    private void approve(Device target) throws Exception {
        target.forwarding.approvePair(target.forwarding.pendingPair().getString("requestId"));
    }

    @Test public void senderRequestNeedsExactApprovalThenAutomaticallyFinalizes() throws Exception {
        request(sender, receiver);
        JSONObject pending = receiver.forwarding.pendingPair();
        assertEquals(sender.stable, pending.getString("peerId"));
        assertEquals("Verified " + sender.stable, pending.getString("peerName"));
        assertFalse(pending.has("credential"));
        assertFalse(pending.has("token"));
        assertEquals(202, sender.forwarding.pollPair(sender.to(receiver)).status);
        assertFalse(sender.forwarding.pairState().optBoolean("paired"));
        approve(receiver);
        assertNull(receiver.forwarding.pendingPair());
        assertTrue(receiver.forwarding.hasPairingSession());
        assertTrue(receiver.forwarding.pairingNextWakeupMs() > System.currentTimeMillis());
        assertEquals(200, sender.forwarding.pollPair(sender.to(receiver)).status);
        assertFalse(sender.forwarding.hasPendingPairRequest());
        assertEquals(receiver.stable, sender.prefs.getString(Forwarding.PEER, ""));
        assertEquals(sender.store.meta("pair_sender").getString("token"),
                receiver.store.meta("pair_receiver").getString("token"));
        assertNotEquals(receiver.store.meta("pair_direct_in").getString("credential"),
                receiver.store.meta("pair_receiver").getString("token"));
        assertFalse(sender.prefs.getBoolean(Forwarding.ENABLED, false));
        assertFalse(receiver.prefs.getBoolean(Forwarding.ENABLED, false));
    }

    @Test public void receiverMayInitiateAndSenderApprovalSelectsItsDestination() throws Exception {
        request(receiver, sender);
        approve(sender);
        assertEquals(receiver.stable, sender.prefs.getString(Forwarding.PEER, ""));
        assertTrue(sender.forwarding.pairState().getBoolean("paired"));
        assertEquals(200, receiver.forwarding.pollPair(receiver.to(sender)).status);
        assertEquals(sender.store.meta("pair_sender").getString("id"),
                receiver.store.meta("pair_receiver").getString("id"));
    }

    @Test public void wrongDeviceDoesNotDestroyExistingPair() throws Exception {
        request(sender, receiver);
        approve(receiver);
        assertEquals(200, sender.forwarding.pollPair(sender.to(receiver)).status);
        String pair = sender.store.meta("pair_sender").getString("id");
        Forwarding.Transport ordinary = new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout) {
                return new Forwarding.Reply(503, "{}");
            }
        };
        assertEquals(409, sender.forwarding.requestPair("ordinary-tailnet-peer", "Other device", ordinary).status);
        assertEquals(pair, sender.store.meta("pair_sender").getString("id"));
        assertEquals(receiver.stable, sender.prefs.getString(Forwarding.PEER, ""));
        assertTrue(sender.forwarding.pairState().getBoolean("paired"));
    }

    @Test public void sameRoleAndUnconnectedLocalIdentityCannotRequest() throws Exception {
        receiver.prefs.edit().putString(Forwarding.MODE, "sender").commit();
        assertEquals(409, sender.forwarding.requestPair(receiver.stable, "Same role", sender.to(receiver)).status);
        assertNull(receiver.forwarding.pendingPair());
        sender.store.meta("self_stable_id", null);
        assertEquals(409, sender.forwarding.requestPair(receiver.stable, "No local identity", sender.to(receiver)).status);
    }

    @Test public void staleApprovalAndDeclineNeverPairOrReprompt() throws Exception {
        request(sender, receiver);
        try {
            receiver.forwarding.approvePair(UUID.randomUUID().toString());
            fail("A stale notification must not approve the current request");
        } catch (IllegalStateException expected) { }
        JSONObject pending = receiver.forwarding.pendingPair();
        receiver.forwarding.rejectPair(pending.getString("requestId"));
        assertNull(receiver.forwarding.pendingPair());
        assertEquals(403, sender.forwarding.pollPair(sender.to(receiver)).status);
        assertFalse(sender.forwarding.hasPendingPairRequest());
        assertFalse(sender.forwarding.pairState().optBoolean("paired"));
        assertFalse(receiver.forwarding.pairState().optBoolean("paired"));
    }

    @Test public void credentialPeerAndInstallationAreBoundToExactRequest() throws Exception {
        request(sender, receiver);
        JSONObject pending = sender.store.meta("pair_direct_out");
        JSONObject query = new JSONObject().put("pairingVersion", 2)
                .put("requestId", pending.getString("requestId"))
                .put("installationId", sender.store.meta("installation").getString("id"))
                .put("role", "sender")
                .put("targetInstallationId", receiver.store.meta("installation").getString("id"));
        String auth = "Direct " + pending.getString("credential");
        assertEquals(403, receiver.forwarding.receive("other-stable-id", "Forged name",
                Forwarding.PAIR_STATUS, auth, query.toString()).status);
        assertEquals(403, receiver.forwarding.receive(sender.stable, Forwarding.PAIR_STATUS,
                "Direct " + ForwardProtocol.credential(), query.toString()).status);
        query.put("targetInstallationId", UUID.randomUUID().toString());
        assertEquals(403, receiver.forwarding.receive(sender.stable, Forwarding.PAIR_STATUS,
                auth, query.toString()).status);
        assertNotNull(receiver.forwarding.pendingPair());
    }

    @Test public void lostInitialResponseRetriesSameRequestWithoutNewPrompt() throws Exception {
        Forwarding.Transport delegate = sender.to(receiver);
        final boolean[] first = {true};
        Forwarding.Transport lost = new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                Forwarding.Reply accepted = delegate.request(peer, path, auth, body, timeout);
                if (Forwarding.PAIR.equals(path) && first[0]) {
                    first[0] = false;
                    return new Forwarding.Reply(503, "{}");
                }
                return accepted;
            }
        };
        assertEquals(503, sender.forwarding.requestPair(receiver.stable, "Receiver", lost).status);
        String id = receiver.forwarding.pendingPair().getString("requestId");
        assertEquals(202, sender.forwarding.pollPair(lost).status);
        assertEquals(id, receiver.forwarding.pendingPair().getString("requestId"));
        approve(receiver);
        assertEquals(200, sender.forwarding.pollPair(lost).status);
    }

    @Test public void expirationRoleAndIdentityChangesInvalidateApproval() throws Exception {
        request(sender, receiver);
        String id = receiver.forwarding.pendingPair().getString("requestId");
        JSONObject expired = receiver.store.meta("pair_direct_in");
        expired.put("expiresMs", System.currentTimeMillis() - 1);
        receiver.store.meta("pair_direct_in", expired);
        assertNull(receiver.forwarding.pendingPair());
        assertEquals(0, receiver.forwarding.pairingNextWakeupMs());
        try { receiver.forwarding.approvePair(id); fail("Expired request approved"); }
        catch (IllegalStateException expected) { }
        assertEquals(410, sender.forwarding.pollPair(sender.to(receiver)).status);
        request(sender, receiver);
        id = receiver.forwarding.pendingPair().getString("requestId");
        receiver.prefs.edit().putString(Forwarding.MODE, "sender").commit();
        assertNull(receiver.forwarding.pendingPair());
        try { receiver.forwarding.approvePair(id); fail("Changed role approved"); }
        catch (IllegalStateException expected) { }
        receiver.prefs.edit().putString(Forwarding.MODE, "receiver").commit();
        receiver.forwarding.onLocalNodeIdentity("replacement-stable-id");
        assertNull(receiver.forwarding.pendingPair());
    }

    @Test public void gettersRemainResponsiveAndRoleChangeRejectsInFlightCompletion() throws Exception {
        request(sender, receiver);
        approve(receiver);
        CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
        Forwarding.Transport delegate = sender.to(receiver);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Forwarding.Reply> poll = pool.submit(() -> sender.forwarding.pollPair(new Forwarding.Transport() {
                public boolean ready() { return true; }
                public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                        throws Exception {
                    Forwarding.Reply reply = delegate.request(peer, path, auth, body, timeout);
                    started.countDown();
                    assertTrue(finish.await(5, TimeUnit.SECONDS));
                    return reply;
                }
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Future<String> status = pool.submit(() -> sender.forwarding.pairingStatus());
            assertTrue(status.get(1, TimeUnit.SECONDS).contains("Waiting"));
            sender.prefs.edit().putString(Forwarding.MODE, "receiver").commit();
            finish.countDown();
            assertEquals(409, poll.get(5, TimeUnit.SECONDS).status);
            assertFalse(sender.forwarding.pairState().optBoolean("paired"));
        } finally { finish.countDown(); pool.shutdownNow(); }
    }
}
