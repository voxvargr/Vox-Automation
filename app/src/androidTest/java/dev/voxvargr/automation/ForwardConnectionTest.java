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

import static org.junit.Assert.*;

/** Explicit test delivery through two approved encrypted coordinators; no production tailnet. */
@RunWith(AndroidJUnit4.class)
public final class ForwardConnectionTest {
    private Device sender, receiver;
    private static final Forwarding.Transport OFFLINE = new Forwarding.Transport() {
        public boolean ready() { return false; }
        public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout) {
            throw new AssertionError("Local readiness must not send a network request");
        }
    };

    private static final class Device implements AutoCloseable {
        final Context context;
        final SharedPreferences prefs;
        final ForwardStore store;
        final Forwarding forwarding;
        final String stable = "connection-test-" + UUID.randomUUID();

        Device(String role) throws Exception {
            Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
            String suffix = "connection-test-" + UUID.randomUUID();
            File directory = new File(base.getNoBackupFilesDir(), suffix);
            assertTrue(directory.mkdirs());
            context = new ContextWrapper(base) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return directory; }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    return base.getSharedPreferences(name + "-" + suffix, mode);
                }
                @Override public Object getSystemService(String name) {
                    // Real Android storage with a posting service that is deliberately unavailable.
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
                public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout) {
                    assertEquals(target.stable, peer);
                    if (Forwarding.RECEIPT.equals(path)) target.forwarding.drain(OFFLINE);
                    return target.forwarding.receive(stable, "Verified " + stable, path, auth, body);
                }
            };
        }

        @Override public void close() throws Exception { forwarding.closeForTests(); }
    }

    @Before public void setup() throws Exception {
        sender = new Device("sender");
        receiver = new Device("receiver");
        assertEquals(202, sender.forwarding.requestPair(receiver.stable, "Receiver", sender.to(receiver)).status);
        receiver.forwarding.approvePair(receiver.forwarding.pendingPair().getString("requestId"));
        assertEquals(200, sender.forwarding.pollPair(sender.to(receiver)).status);
        assertTrue(sender.prefs.edit().putBoolean(Forwarding.ENABLED, true).commit());
        assertTrue(receiver.prefs.edit().putBoolean(Forwarding.ENABLED, true).commit());
    }

    @After public void finish() throws Exception {
        if (sender != null) sender.close();
        if (receiver != null) receiver.close();
    }

    @Test public void senderGetsExactDurableReceiptAndTruthfulBlockedPostingStatus() throws Exception {
        Forwarding.Reply reply = sender.forwarding.test(sender.to(receiver));
        assertEquals(200, reply.status);
        JSONObject result = new JSONObject(reply.body);
        assertEquals("notification_test", result.getString("kind"));
        assertTrue(result.getBoolean("durable"));
        assertEquals("Receiver", result.getString("peerName"));
        assertEquals("blocked", result.getString("renderStatus"));
        assertEquals("notification_service_unavailable", result.getString("notificationError"));
        String id = result.getString("eventId");
        assertEquals("received", sender.store.event(id).state);
        assertEquals("blocked", receiver.store.event(id).state);
        assertEquals(id, sender.store.meta("last_receipt").getString("eventId"));
        assertEquals(1, sender.store.rows("out", "", new String[0], 20).size());
        assertEquals(1, receiver.store.rows("in", "", new String[0], 20).size());
    }

    @Test public void receiverReportsLocalPostingBlockWithoutClaimingMissingPairOrNetworkProof() throws Exception {
        Forwarding.Reply reply = receiver.forwarding.test(OFFLINE);
        assertEquals(403, reply.status);
        JSONObject result = new JSONObject(reply.body);
        assertEquals("receiver_readiness", result.getString("kind"));
        assertTrue(result.getBoolean("paired"));
        assertTrue(result.getBoolean("forwardingEnabled"));
        assertTrue(result.getBoolean("localOnly"));
        assertEquals("notification_service_unavailable", result.getString("notificationError"));
        assertFalse(result.has("error"));
        assertEquals(0, receiver.store.rows("in", "", new String[0], 20).size());
    }

    @Test public void forwardingOffAndMissingPairAreDistinctAndDoNotSend() throws Exception {
        sender.prefs.edit().putBoolean(Forwarding.ENABLED, false).commit();
        assertEquals("notification_forwarding_disabled", new JSONObject(sender.forwarding.test(OFFLINE).body).getString("error"));
        receiver.prefs.edit().putBoolean(Forwarding.ENABLED, false).commit();
        Forwarding.Reply off = receiver.forwarding.test(OFFLINE);
        assertEquals(409, off.status);
        assertTrue(new JSONObject(off.body).getBoolean("paired"));
        assertEquals("notification_forwarding_disabled", new JSONObject(off.body).getString("error"));
        receiver.forwarding.revokePair();
        JSONObject unpaired = new JSONObject(receiver.forwarding.test(OFFLINE).body);
        assertFalse(unpaired.getBoolean("paired"));
        assertEquals("notification_pair_missing", unpaired.getString("error"));
        assertEquals(0, sender.store.rows("out", "", new String[0], 20).size());
    }

    private void invalidAck(String bodyType, String expected) throws Exception {
        Forwarding.Transport invalid = new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                assertEquals(Forwarding.EVENTS, path);
                if ("malformed".equals(bodyType)) return new Forwarding.Reply(200, "not-json");
                String event = "wrong_event".equals(bodyType) ? UUID.randomUUID().toString() : new JSONObject(body).getString("eventId");
                Object durable = "string_durable".equals(bodyType) ? "true" : !"not_durable".equals(bodyType);
                return new Forwarding.Reply(200, new JSONObject().put("eventId", event).put("durable", durable).toString());
            }
        };
        Forwarding.Reply reply = sender.forwarding.test(invalid);
        assertEquals(502, reply.status);
        JSONObject result = new JSONObject(reply.body);
        assertFalse(result.getBoolean("durable"));
        assertEquals(expected, result.getString("error"));
        assertEquals("failed", sender.store.event(result.getString("eventId")).state);
        assertNull(sender.store.meta("last_receipt"));
        assertEquals(1, sender.store.rows("out", "", new String[0], 20).size());
        assertEquals(0, receiver.store.rows("in", "", new String[0], 20).size());
    }

    @Test public void malformedAckCannotBecomeSuccessfulTest() throws Exception {
        invalidAck("malformed", "test_ack_malformed");
    }

    @Test public void nondurableAckCannotBecomeSuccessfulTest() throws Exception {
        invalidAck("not_durable", "test_ack_not_durable");
    }

    @Test public void wrongEventAckCannotBecomeSuccessfulTest() throws Exception {
        invalidAck("wrong_event", "test_ack_event_mismatch");
    }

    @Test public void coercedStringDurabilityIsRejected() throws Exception {
        invalidAck("string_durable", "test_ack_not_durable");
    }

    @Test public void lostReceiptQueryPreservesDurableAckWithoutResending() throws Exception {
        Forwarding.Transport delegate = sender.to(receiver);
        int[] events = {0}, receipts = {0};
        Forwarding.Reply reply = sender.forwarding.test(new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                if (Forwarding.RECEIPT.equals(path)) {
                    receipts[0]++;
                    throw new java.io.IOException("Synthetic lost receipt query");
                }
                events[0]++;
                return delegate.request(peer, path, auth, body, timeout);
            }
        });
        assertEquals(200, reply.status);
        JSONObject result = new JSONObject(reply.body);
        assertTrue(result.getBoolean("durable"));
        assertEquals("pending_render", result.getString("renderStatus"));
        assertEquals(1, events[0]);
        assertEquals(1, receipts[0]);
        assertEquals(result.getString("eventId"), sender.store.meta("last_receipt").getString("eventId"));
        assertEquals(1, receiver.store.rows("in", "", new String[0], 20).size());
    }

    @Test public void revokedInFlightTestDoesNotResurrectCanceledRow() throws Exception {
        Forwarding.Transport delegate = sender.to(receiver);
        Forwarding.Reply reply = sender.forwarding.test(new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                Forwarding.Reply accepted = delegate.request(peer, path, auth, body, timeout);
                if (Forwarding.EVENTS.equals(path)) sender.forwarding.revokePair();
                return accepted;
            }
        });
        assertEquals(409, reply.status);
        assertEquals("test_configuration_changed", new JSONObject(reply.body).getString("error"));
        ForwardStore.Row row = sender.store.rows("out", "", new String[0], 20).get(0);
        assertEquals("canceled", row.state);
        assertEquals("pairing_revoked", row.error);
        assertNull(sender.store.meta("last_receipt"));
        assertFalse(sender.forwarding.pairState().getBoolean("paired"));
    }

    @Test public void absentPostingStatusDoesNotInventPendingOrPosted() throws Exception {
        Forwarding.Transport delegate = sender.to(receiver);
        Forwarding.Reply reply = sender.forwarding.test(new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                Forwarding.Reply response = delegate.request(peer, path, auth, body, timeout);
                JSONObject result = new JSONObject(response.body);
                result.remove("renderStatus");
                result.remove("notificationError");
                return new Forwarding.Reply(response.status, result.toString());
            }
        });
        assertEquals(200, reply.status);
        JSONObject result = new JSONObject(reply.body);
        assertTrue(result.getBoolean("durable"));
        assertEquals("unknown", result.getString("renderStatus"));
        String text = ForwardTestFeedback.describe(reply.status, reply.body);
        assertTrue(text.contains("saved the test notification"));
        assertTrue(text.contains("posting status is unconfirmed"));
        assertFalse(text.contains("posting is still pending"));
    }

    @Test public void ordinaryWorkerCannotDuplicateExplicitTestDuringRequest() throws Exception {
        Forwarding.Transport delegate = sender.to(receiver);
        Forwarding.Transport[] transport = new Forwarding.Transport[1];
        int[] eventRequests = {0};
        transport[0] = new Forwarding.Transport() {
            public boolean ready() { return true; }
            public Forwarding.Reply request(String peer, String path, String auth, String body, int timeout)
                    throws Exception {
                if (Forwarding.EVENTS.equals(path)) {
                    eventRequests[0]++;
                    sender.forwarding.drain(transport[0]);
                }
                return delegate.request(peer, path, auth, body, timeout);
            }
        };
        assertEquals(200, sender.forwarding.test(transport[0]).status);
        assertEquals(1, eventRequests[0]);
        assertEquals(1, sender.store.rows("out", "", new String[0], 20).size());
        assertEquals(1, receiver.store.rows("in", "", new String[0], 20).size());
    }

    @Test public void receiptCannotReadEventFromReplacedPair() throws Exception {
        JSONObject result = new JSONObject(sender.forwarding.test(sender.to(receiver)).body);
        JSONObject pair = receiver.store.meta("pair_receiver");
        pair.put("id", UUID.randomUUID().toString());
        receiver.store.meta("pair_receiver", pair);
        Forwarding.Reply receipt = receiver.forwarding.receive(sender.stable, Forwarding.RECEIPT,
                "Bearer " + pair.getString("token"), new JSONObject().put("eventId", result.getString("eventId")).toString());
        assertEquals(404, receipt.status);
    }
}
