package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.app.Notification;
import android.os.Bundle;
import android.os.Process;
import android.service.notification.StatusBarNotification;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.UUID;

import static org.junit.Assert.*;

/** Real Android SQLite/Keystore failure tests; no tailnet connectivity is claimed by these tests. */
@RunWith(AndroidJUnit4.class)
public final class ForwardingStorageTest {
    private Context context;
    private ForwardStore store;
    private Forwarding forwarding;
    private final String source = UUID.randomUUID().toString();
    private final String peer = "test-stable-source";
    private final String token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private final String pair = UUID.randomUUID().toString();
    private String destination;

    private static final Forwarding.Transport OFFLINE = new Forwarding.Transport() {
        public boolean ready() { return false; }
        public Forwarding.Reply request(String peer, String path, String authorization, String body, int timeout) {
            throw new AssertionError("This storage test must not use a network transport");
        }
    };

    @Before public void setup() throws Exception {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String suffix = "test-" + UUID.randomUUID();
        File privateDirectory = new File(base.getNoBackupFilesDir(), suffix);
        assertTrue(privateDirectory.mkdirs());
        context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return privateDirectory; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return base.getSharedPreferences(name + "-" + suffix, mode);
            }
            @Override public Object getSystemService(String name) {
                // Exercise truthful durable receipt when Android cannot display an alert.
                return Context.NOTIFICATION_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
        };
        store = new ForwardStore(context);
        forwarding = new Forwarding(context, store, () -> { });
        destination = store.meta("installation").getString("id");
        AutomationPrefs.get(context).edit().putString(Forwarding.MODE, "receiver")
                .putBoolean(Forwarding.ENABLED, true).commit();
        store.meta("pair_receiver", new JSONObject().put("id", pair).put("peerId", peer)
                .put("peerInstallationId", source).put("token", token));
    }

    @After public void finish() throws Exception {
        if (forwarding != null) forwarding.closeForTests();
    }

    private JSONObject event(String instance, long revision, String kind, String text) throws Exception {
        long now = System.currentTimeMillis();
        return new JSONObject().put("version", 1).put("eventId", UUID.randomUUID().toString())
                .put("sourceInstallationId", source).put("destinationInstallationId", destination)
                .put("sourceName", "Synthetic Sender").put("instanceId", instance).put("revision", revision)
                .put("kind", kind).put("observedMs", now).put("expiresMs", now + 24 * 60 * 60_000L)
                .put("pairId", pair).put("capturedEligible", true)
                .put("content", new JSONObject().put("package", "test.synthetic.app")
                        .put("appLabel", "Synthetic").put("title", "Test").put("text", text));
    }
    private Forwarding.Reply accept(JSONObject event) {
        return forwarding.receive(peer, Forwarding.EVENTS, "Bearer " + token, event.toString());
    }

    @Test public void receiptIsDurableAndPayloadIsEncryptedAtRest() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(), 1, "state", "PRIVATE_SYNTHETIC_BODY");
        Forwarding.Reply reply = accept(input);
        assertEquals(200, reply.status);
        assertTrue(new JSONObject(reply.body).getBoolean("durable"));
        forwarding.drain(OFFLINE);
        assertEquals("blocked", store.event(input.getString("eventId")).state);
        try (android.database.Cursor cursor = store.getReadableDatabase().rawQuery(
                "SELECT payload FROM events WHERE id=?", new String[]{input.getString("eventId")})) {
            assertTrue(cursor.moveToFirst());
            assertFalse(new String(cursor.getBlob(0), StandardCharsets.UTF_8).contains("PRIVATE_SYNTHETIC_BODY"));
        }
        forwarding.closeForTests(); forwarding = null;
        store = new ForwardStore(context);
        assertEquals("PRIVATE_SYNTHETIC_BODY", store.event(input.getString("eventId")).payload
                .getJSONObject("content").getString("text"));
        store.close();
    }

    @Test public void sqliteFailureRollsBackAndNeverAcknowledges() throws Exception {
        store.getWritableDatabase().execSQL("DROP TABLE rendered");
        JSONObject input = event(UUID.randomUUID().toString(), 1, "state", "synthetic");
        Forwarding.Reply reply = accept(input);
        assertEquals(503, reply.status);
        assertFalse(new JSONObject(reply.body).optBoolean("durable"));
        assertNull(store.event(input.getString("eventId")));
        assertFalse(store.hasReceipt(input.getString("eventId"), peer, pair));
    }

    @Test public void lostAckRetryIsIdempotentIncludingAfterHistoryClear() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(), 1, "message", "same event");
        assertEquals(200, accept(input).status);
        forwarding.drain(OFFLINE);
        forwarding.clearHistory();
        assertEquals(200, accept(input).status);
        assertEquals(0, store.rows("in", "", new String[0], 20).size());
        assertTrue(store.hasReceipt(input.getString("eventId"), peer, pair));
    }

    @Test public void reverseOrderPreservesBothMessagesWithoutRollingBackCurrentState() throws Exception {
        String instance = UUID.randomUUID().toString();
        JSONObject newer = event(instance, 2, "message", "B");
        JSONObject older = event(instance, 1, "message", "A");
        assertEquals(200, accept(newer).status);
        assertEquals(200, accept(older).status);
        forwarding.drain(OFFLINE);
        assertEquals(2, store.rows("in", "", new String[0], 20).size());
        assertEquals(2, store.rendered(source + ":" + instance).getLong("revision"));
        assertEquals(newer.getString("eventId"), store.rendered(source + ":" + instance).getString("eventId"));
        assertEquals("older_revision_saved_silently", store.event(older.getString("eventId")).error);
    }

    @Test public void removalBeforeOlderUpsertCannotResurrect() throws Exception {
        String instance = UUID.randomUUID().toString();
        assertEquals(200, accept(event(instance, 3, "remove", "")).status);
        assertEquals(200, accept(event(instance, 2, "state", "old ringing")).status);
        forwarding.drain(OFFLINE);
        assertTrue(store.rendered(source + ":" + instance).getBoolean("removed"));
        assertEquals(3, store.rendered(source + ":" + instance).getLong("revision"));
    }

    @Test public void separateIdenticalTextMessagesAreBothSaved() throws Exception {
        String instance = UUID.randomUUID().toString();
        assertEquals(200, accept(event(instance, 1, "message", "identical")).status);
        assertEquals(200, accept(event(instance, 2, "message", "identical")).status);
        assertEquals(2, store.rows("in", "", new String[0], 20).size());
    }

    @Test public void wrongPeerWrongDestinationAndMalformedEventsAreRejected() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(), 1, "state", "synthetic");
        assertEquals(403, forwarding.receive("other-stable-node", Forwarding.EVENTS,
                "Bearer " + token, input.toString()).status);
        assertEquals(403, forwarding.receive(peer, Forwarding.EVENTS, "Bearer wrong", input.toString()).status);
        input.put("destinationInstallationId", UUID.randomUUID().toString());
        assertEquals(403, accept(input).status);
        assertEquals(400, forwarding.receive(peer, Forwarding.EVENTS,"Bearer " + token,"{}").status);
        assertEquals(0, store.rows("in", "", new String[0], 20).size());
    }

    @Test public void receiverOffRejectsWithoutTouchingEnrollmentOrHistory() throws Exception {
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED, false).commit();
        assertEquals(409, accept(event(UUID.randomUUID().toString(),1,"state","synthetic")).status);
        assertNotNull(store.meta("pair_receiver"));
        assertEquals(destination, store.meta("installation").getString("id"));
    }

    @Test public void staleRingingIsTerminalNotANewCall() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(),1,"state","ringing");
        input.put("transient", true).put("observedMs", System.currentTimeMillis()-120_000)
                .put("expiresMs", System.currentTimeMillis()-60_001);
        assertEquals(410, accept(input).status);
        assertEquals(0, store.rows("in", "", new String[0], 20).size());
    }

    @Test public void interruptedSenderResumesSameEventId() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(),1,"state","synthetic");
        store.insert(input,"out",peer,pair,"sending");
        forwarding.closeForTests(); forwarding=null;
        store = new ForwardStore(context);
        forwarding = new Forwarding(context,store,()->{});
        assertEquals("pending",store.event(input.getString("eventId")).state);
        assertEquals(1,store.pendingCount());
    }

    @Test public void explicitDisableCancelsInsteadOfReplayingOnEnable() throws Exception {
        JSONObject input = event(UUID.randomUUID().toString(),1,"state","synthetic");
        store.insert(input,"out",peer,pair,"pending");
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,false).commit();
        forwarding.onSettingsChanged("test disable"); forwarding.drain(OFFLINE);
        assertEquals("canceled",store.event(input.getString("eventId")).state);
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,true).commit();
        forwarding.onSettingsChanged("test enable"); forwarding.drain(OFFLINE);
        assertEquals("canceled",store.event(input.getString("eventId")).state);
        assertEquals(0,store.pendingCount());
    }

    @Test public void migrationIsIdempotentAndDoesNotImportSmsArchiveIntoOutbox() throws Exception {
        forwarding.closeForTests(); forwarding=null;
        store = new ForwardStore(context);
        store.meta("migration_v1",null);
        AutomationPrefs.get(context).edit().putBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE,true)
                .putString(AutomationPrefs.WORK_FORWARD_DESTINATION,"legacy-number")
                .putString(AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,"raw-retired-fixture")
                .putStringSet(AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES,
                        new HashSet<>(Arrays.asList("test.selected.app")))
                .remove(Forwarding.PACKAGES).commit();
        forwarding = new Forwarding(context,store,()->{});
        assertFalse(AutomationPrefs.get(context).getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE,true));
        assertFalse(AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED,true));
        assertEquals("raw-retired-fixture",store.meta("legacy_sms_archive").getJSONObject("values")
                .getString(AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES));
        assertEquals(0,store.pendingCount());
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,true).commit();
        ForwardMigration.run(context,store);
        assertTrue(AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED,false));
    }

    @Test public void vaultRejectsTampering() throws Exception {
        SecureVault vault = new SecureVault(context);
        byte[] encrypted = vault.seal("synthetic-secret".getBytes(StandardCharsets.UTF_8));
        encrypted[encrypted.length-1] ^= 1;
        try { vault.open(encrypted); fail("Authentication failure expected"); }
        catch (java.security.GeneralSecurityException expected) { }
    }

    @Test public void notificationPairRequiresExplicitReceiverApprovalAndFreshPermanentSecret() throws Exception {
        JSONObject offer=forwarding.createPairingOffer();
        String authorization="Pair "+offer.getString("credential");
        JSONObject input=new JSONObject().put("version",1).put("senderInstallationId",source)
                .put("senderName","Synthetic sender");
        Forwarding.Reply requested=forwarding.receive(peer,Forwarding.PAIR,authorization,input.toString());
        assertEquals(202,requested.status);
        String requestId=new JSONObject(requested.body).getString("requestId");
        JSONObject query=new JSONObject().put("requestId",requestId);
        assertEquals(202,forwarding.receive(peer,Forwarding.PAIR_STATUS,authorization,query.toString()).status);
        assertNotNull(forwarding.pendingPair());
        forwarding.approvePair();
        Forwarding.Reply approved=forwarding.receive(peer,Forwarding.PAIR_STATUS,authorization,query.toString());
        assertEquals(200,approved.status);
        JSONObject result=new JSONObject(approved.body);
        assertNotEquals(offer.getString("credential"),result.getString("token"));
        assertEquals(result.getString("token"),store.meta("pair_receiver").getString("token"));
        assertEquals(403,forwarding.receive("unpaired-stable-node",Forwarding.PAIR_STATUS,authorization,query.toString()).status);
        forwarding.revokePair();
        assertNull(store.meta("pair_receiver"));
    }

    private void senderReady() throws Exception {
        AutomationPrefs.get(context).edit().putString(Forwarding.MODE,"sender")
                .putString(Forwarding.PEER,peer).putBoolean(Forwarding.ENABLED,true)
                .putStringSet(Forwarding.PACKAGES,new HashSet<>(Arrays.asList("test.synthetic.app")))
                .putBoolean(Forwarding.RULE_ENABLED,true).putInt(Forwarding.ALLOW_START,0)
                .putInt(Forwarding.ALLOW_END,0).putStringSet(Forwarding.DAYS,
                        new HashSet<>(Arrays.asList("1","2","3","4","5","6","7"))).commit();
        store.meta("pair_sender",new JSONObject().put("id",pair).put("peerId",peer)
                .put("peerInstallationId",source).put("token",token));
    }

    private StatusBarNotification notification(String packageName,String text,long... messageTimes) {
        Notification notification = new Notification.Builder(context,"synthetic")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Synthetic conversation")
                .setContentText(text).setCategory(Notification.CATEGORY_MESSAGE).build();
        if (messageTimes.length>0) {
            Bundle[] messages = new Bundle[messageTimes.length];
            for(int index=0;index<messageTimes.length;index++) {
                messages[index]=new Bundle();messages[index].putCharSequence("text",text);
                messages[index].putCharSequence("sender","Synthetic contact");
                messages[index].putLong("time",messageTimes[index]);
            }
            notification.extras.putParcelableArray(Notification.EXTRA_MESSAGES,messages);
        }
        return new StatusBarNotification(packageName,packageName,1,"conversation",Process.myUid(),0,0,
                notification,Process.myUserHandle(),System.currentTimeMillis());
    }

    @Test public void captureBaselineNeverBurstsAndNewMessageOnSameKeyStillQueues() throws Exception {
        senderReady();
        forwarding.baseline(new StatusBarNotification[]{notification("test.synthetic.app","identical",1000)});
        forwarding.drain(OFFLINE);
        assertEquals(0,store.pendingCount());
        forwarding.capture(notification("test.synthetic.app","identical",1000,2000),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        assertEquals(1,store.pendingCount());
        JSONObject content=store.rows("out","",new String[0],10).get(0).payload.getJSONObject("content");
        assertEquals(1,content.getJSONArray("messages").length());
        assertEquals(2000,content.getJSONArray("messages").getJSONObject(0).getLong("timeMs"));
        forwarding.capture(notification("test.synthetic.app","identical",1000,2000),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        assertEquals(1,store.pendingCount());
    }

    @Test public void unselectedAndDisabledPostsAreNotPersisted() throws Exception {
        senderReady();
        forwarding.baseline(new StatusBarNotification[0]);forwarding.drain(OFFLINE);
        forwarding.capture(notification("test.unselected.app","private unselected"),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        try(android.database.Cursor rows=store.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM capture",null)) {
            assertTrue(rows.moveToFirst());assertEquals(0,rows.getInt(0));
        }
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,false).commit();
        forwarding.capture(notification("test.synthetic.app","private while Off"),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        assertEquals(0,store.pendingCount());
        try(android.database.Cursor rows=store.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM capture",null)) {
            assertTrue(rows.moveToFirst());assertEquals(0,rows.getInt(0));
        }
    }

    @Test public void inFlightFailureAfterDisableCannotResurrectCanceledContent() throws Exception {
        senderReady();forwarding.baseline(new StatusBarNotification[0]);forwarding.drain(OFFLINE);
        forwarding.capture(notification("test.synthetic.app","synthetic"),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        String id=store.rows("out","",new String[0],10).get(0).id;
        forwarding.drain(new Forwarding.Transport() {
            public boolean ready(){return true;}
            public Forwarding.Reply request(String p,String path,String auth,String body,int timeout) throws Exception {
                AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,false).commit();
                forwarding.cancelAll("test_disable_during_request");
                throw new java.io.IOException("synthetic lost ACK");
            }
        });
        assertEquals("canceled",store.event(id).state);
        AutomationPrefs.get(context).edit().putBoolean(Forwarding.ENABLED,true).commit();
        forwarding.drain(OFFLINE);
        assertEquals("canceled",store.event(id).state);
    }

    @Test public void lostAckAcrossTwoDurableBackendsRetriesSameEventWithoutDuplicateInbox() throws Exception {
        File senderDirectory=new File(context.getNoBackupFilesDir(),"sender-installation");
        assertTrue(senderDirectory.mkdirs());
        Context senderContext=new ContextWrapper(context) {
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){return senderDirectory;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){return context.getSharedPreferences("sender-"+name,mode);}
        };
        ForwardStore senderStore=new ForwardStore(senderContext);
        Forwarding sender=new Forwarding(senderContext,senderStore,()->{});
        try {
            String senderInstallation=senderStore.meta("installation").getString("id");
            store.meta("pair_receiver",new JSONObject().put("id",pair).put("peerId",peer)
                    .put("peerInstallationId",senderInstallation).put("token",token));
            senderStore.meta("pair_sender",new JSONObject().put("id",pair).put("peerId","receiver-stable")
                    .put("peerInstallationId",destination).put("token",token));
            AutomationPrefs.get(senderContext).edit().putString(Forwarding.MODE,"sender")
                    .putString(Forwarding.PEER,"receiver-stable").putBoolean(Forwarding.ENABLED,true)
                    .putStringSet(Forwarding.PACKAGES,new HashSet<>(Arrays.asList("test.synthetic.app")))
                    .putBoolean(Forwarding.RULE_ENABLED,true).putInt(Forwarding.ALLOW_START,0)
                    .putInt(Forwarding.ALLOW_END,0).putStringSet(Forwarding.DAYS,
                            new HashSet<>(Arrays.asList("1","2","3","4","5","6","7"))).commit();
            sender.baseline(new StatusBarNotification[0]);sender.drain(OFFLINE);
            sender.capture(notification("test.synthetic.app","synthetic lost ACK fixture"),System.currentTimeMillis());
            sender.drain(OFFLINE);
            String eventId=senderStore.rows("out","",new String[0],10).get(0).id;
            final int[] attempts={0};
            Forwarding.Transport localProtocol=new Forwarding.Transport(){
                public boolean ready(){return true;}
                public Forwarding.Reply request(String target,String path,String auth,String body,int timeout)throws Exception{
                    assertEquals("receiver-stable",target);
                    Forwarding.Reply durable=forwarding.receive(peer,path,auth,body);
                    assertEquals(200,durable.status);
                    if(attempts[0]++==0)throw new java.io.IOException("Synthetic response lost after durable commit");
                    return durable;
                }
            };
            sender.drain(localProtocol);
            assertEquals("pending",senderStore.event(eventId).state);
            sender.reconsiderDelivery();sender.drain(localProtocol);
            assertEquals("received",senderStore.event(eventId).state);
            assertEquals(2,attempts[0]);
            assertEquals(1,store.rows("in","",new String[0],10).size());
        } finally {sender.closeForTests();}
    }

    @Test public void changedLocalNodeIdentityRequiresPairingWithoutLosingHistoryOrOtherFeatures() throws Exception {
        AutomationPrefs.get(context).edit().putBoolean("vox_taildrop_receive",true)
                .putStringSet(Forwarding.PACKAGES,new HashSet<>(Arrays.asList("test.synthetic.app"))).commit();
        JSONObject pending=event(UUID.randomUUID().toString(),1,"state","pending synthetic");
        store.insert(pending,"out",peer,pair,"pending");
        JSONObject saved=event(UUID.randomUUID().toString(),1,"message","saved synthetic");
        assertEquals(200,accept(saved).status);
        forwarding.drain(OFFLINE);
        forwarding.onLocalNodeIdentity("stable-first");
        assertNotNull(store.meta("pair_receiver"));
        assertEquals("stable-first",store.meta("pair_receiver").getString("localStableId"));
        assertEquals("pending",store.event(pending.getString("eventId")).state);
        forwarding.onLocalNodeIdentity("stable-reenrolled");
        assertNull(store.meta("pair_receiver"));
        assertNull(store.meta("pair_sender"));
        assertEquals("canceled",store.event(pending.getString("eventId")).state);
        assertNotNull(store.event(saved.getString("eventId")));
        assertTrue(AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED,false));
        assertTrue(AutomationPrefs.get(context).getBoolean("vox_taildrop_receive",false));
        assertTrue(AutomationPrefs.get(context).getStringSet(Forwarding.PACKAGES,new HashSet<>()).contains("test.synthetic.app"));
        assertEquals(destination,store.meta("installation").getString("id"));
        assertTrue(forwarding.status().contains("pairing again"));
    }

    @Test public void textFiltersCannotMatchMessageIdsTimestampsOrJsonFieldNames() throws Exception {
        JSONObject snapshot=new JSONObject().put("title","Readable title").put("text","Readable body")
                .put("expandedText","Expanded content").put("package","metadata.package")
                .put("lines",new org.json.JSONArray().put("Readable line"))
                .put("messages",new org.json.JSONArray().put(new JSONObject().put("messageId","secretmetadatahash")
                        .put("timeMs",987654321).put("sender","Readable sender").put("text","Readable message")));
        String text=ForwardCapture.searchText(snapshot);
        assertTrue(text.contains("Readable title"));assertTrue(text.contains("Readable line"));
        assertTrue(text.contains("Readable sender"));assertTrue(text.contains("Readable message"));
        assertFalse(text.contains("messageId"));assertFalse(text.contains("secretmetadatahash"));
        assertFalse(text.contains("987654321"));assertFalse(text.contains("metadata.package"));
        assertFalse(ForwardRules.matches(new HashSet<>(Arrays.asList("test.synthetic.app")),
                "test.synthetic.app",text,"secretmetadatahash",""));
    }

    private StatusBarNotification messageHistory(String[] bodies,long[] times) {
        StatusBarNotification notification=notification("test.synthetic.app",bodies[bodies.length-1]);
        Bundle[] entries=new Bundle[bodies.length];
        for(int index=0;index<bodies.length;index++) {
            entries[index]=new Bundle();entries[index].putCharSequence("text",bodies[index]);
            entries[index].putCharSequence("sender","Synthetic sender");entries[index].putLong("time",times[index]);
        }
        notification.getNotification().extras.putParcelableArray(Notification.EXTRA_MESSAGES,entries);
        return notification;
    }

    @Test public void historicalMessageFiltersCannotIncludeOrExcludeAnUnrelatedNewEntry() throws Exception {
        senderReady();
        AutomationPrefs.get(context).edit().putString("vox_forward_include","urgent")
                .putString("vox_forward_exclude","blocked").commit();
        forwarding.baseline(new StatusBarNotification[]{messageHistory(new String[]{"urgent old"},new long[]{1000})});
        forwarding.drain(OFFLINE);
        forwarding.capture(messageHistory(new String[]{"urgent old","ordinary new"},new long[]{1000,2000}),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        assertEquals(0,store.pendingCount());
        forwarding.baseline(new StatusBarNotification[]{messageHistory(new String[]{"blocked old"},new long[]{3000})});
        forwarding.drain(OFFLINE);
        forwarding.capture(messageHistory(new String[]{"blocked old","urgent new"},new long[]{3000,4000}),System.currentTimeMillis());
        forwarding.drain(OFFLINE);
        assertEquals(1,store.pendingCount());
        org.json.JSONArray sent=store.rows("out","",new String[0],10).get(0).payload.getJSONObject("content").getJSONArray("messages");
        assertEquals(1,sent.length());assertEquals("urgent new",sent.getJSONObject(0).getString("text"));
    }
}
