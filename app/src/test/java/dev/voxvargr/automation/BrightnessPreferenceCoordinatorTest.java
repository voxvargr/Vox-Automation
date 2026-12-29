package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** Fault-injected ownership/journal tests; no claim about real firmware acceptance. */
public class BrightnessPreferenceCoordinatorTest {
    private static final String APP = "dev.voxvargr.automation";

    @Test public void disabledNeutralDefaultsDoNotProbeOrWrite() throws Exception {
        Rig rig = new Rig(1);
        JSONObject settings = rig.coordinator.settings();
        assertFalse(settings.getBoolean("enabled"));
        assertEquals(0, settings.getInt("weight"));
        assertEquals(0, rig.backend.operations);
    }

    @Test public void sameWeightIsNoOpAndChangedWeightUsesSavedUnweightedBaseline() throws Exception {
        Rig rig = new Rig(1);
        assertEquals("ACTIVE_VERIFIED", rig.apply(20).getString("status"));
        float once = nit(rig.backend.current.get("panel0"), 1);
        assertEquals(1, rig.backend.writes);
        rig.apply(20);
        assertEquals(1, rig.backend.writes);
        assertEquals(once, nit(rig.backend.current.get("panel0"), 1), 0f);
        rig.apply(10);
        assertEquals((float) (10 * StrictMath.pow(2, .1)), nit(rig.backend.current.get("panel0"), 1), 0f);
        JSONObject record = rig.record("panel0");
        assertEquals(10f, (float) record.getJSONObject("unweightedBaseline").getJSONArray("nits").getDouble(1), 0f);
    }

    @Test public void neutralRemovesOriginalDefaultOverrideAndDisableDoesNotRepeat() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        JSONObject result = rig.apply(0);
        assertEquals("ACTIVE_VERIFIED", result.getString("status"));
        assertEquals("DEFAULT", rig.backend.current.get("panel0").getString("provenance"));
        assertEquals(rig.backend.original.get("panel0").getString("fingerprint"), rig.backend.current.get("panel0").getString("fingerprint"));
        assertTrue(rig.backend.lastRequest.isNull("configuration"));
        assertEquals("DEFAULT", rig.backend.lastRequest.getString("originalProvenance"));
        assertFalse(rig.record("panel0").getBoolean("managed"));
        rig.coordinator.restoreOriginal();
        assertEquals(2, rig.backend.writes);
    }

    @Test public void fullExplicitOverrideAndOriginalAttributionAreRestored() throws Exception {
        Rig rig = new Rig(1);
        rig.backend.setOriginalExplicit("panel0", "android.learning");
        String original = BrightnessPreferenceRepository.canonical(rig.backend.current.get("panel0").getJSONObject("configuration"));
        rig.apply(20);
        rig.coordinator.restoreOriginal();
        JSONObject restored = rig.backend.current.get("panel0");
        assertEquals(original, BrightnessPreferenceRepository.canonical(restored.getJSONObject("configuration")));
        assertEquals("android.learning", restored.getString("storedPackage"));
        assertEquals("PER_DISPLAY_OVERRIDE", restored.getString("provenance"));
    }

    @Test public void externalConfigurationIsPreservedOnStatusDisableAndApply() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        rig.backend.replaceExternally("panel0", 31);
        String external = rig.backend.current.get("panel0").toString();
        assertEquals("CHANGED_EXTERNALLY", rig.coordinator.checkStatus().getString("status"));
        assertEquals("CHANGED_EXTERNALLY", rig.apply(20).getString("status"));
        rig.coordinator.restoreOriginal();
        assertEquals(external, rig.backend.current.get("panel0").toString());
        assertEquals(1, rig.backend.writes);
    }

    @Test public void attributionChangeAloneStopsOwnership() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        JSONObject snapshot = rig.backend.current.get("panel0");
        snapshot.put("storedPackage", "another.owner");
        rig.backend.provenance(snapshot);
        assertEquals("CHANGED_EXTERNALLY", rig.coordinator.checkStatus().getString("status"));
        rig.coordinator.restoreOriginal();
        assertEquals(1, rig.backend.writes);
    }

    @Test public void changedGlobalContextRetainsOwnedOverrideAndBlocksUnsafeRestore() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        JSONObject display = rig.backend.current.get("panel0");
        String originalToken = display.getString("provenanceFingerprint");
        String ownedFingerprint = display.getString("fingerprint");
        display.put("provenanceFingerprint", BrightnessPreferenceRepository.hash("changed global fallback"));
        JSONObject checked = rig.coordinator.checkStatus();
        assertEquals("UNSUPPORTED", checked.getString("status"));
        assertTrue(checked.getBoolean("recoveryPending"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
        assertFalse(rig.record("panel0").getBoolean("externallyChanged"));
        assertEquals("UNSUPPORTED", rig.apply(20).getString("status"));
        JSONObject disabled = rig.coordinator.restoreOriginal();
        assertFalse(disabled.getBoolean("enabled"));
        assertTrue(disabled.getBoolean("restorePending"));
        assertEquals("UNSUPPORTED", disabled.getString("status"));
        assertEquals(1, rig.backend.writes);
        assertEquals(ownedFingerprint, display.getString("fingerprint"));
        // If the original context returns, a fresh explicit restore can use its verified path.
        display.put("provenanceFingerprint", originalToken);
        assertEquals("ACTIVE_VERIFIED", rig.coordinator.restoreOriginal().getString("status"));
        assertFalse(rig.record("panel0").getBoolean("managed"));
    }

    @Test public void adoptRejectsWeightedOutputAndArchivesReplacedOriginal() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        assertEquals("REJECTED", rig.coordinator.adoptCurrentBaseline().getString("status"));
        rig.backend.replaceExternally("panel0", 30);
        assertEquals("READABLE", rig.coordinator.adoptCurrentBaseline().getString("status"));
        assertEquals(1, rig.store.load().getJSONArray("history").length());
        assertFalse(rig.coordinator.settings().getBoolean("enabled"));
        rig.apply(10);
        assertEquals((float) (30 * StrictMath.pow(2, .1)), nit(rig.backend.current.get("panel0"), 1), 0f);
    }

    @Test public void failurePreparingDurableJournalCannotWriteSystem() throws Exception {
        Rig rig = new Rig(2);
        rig.store.failSaves = true;
        assertEquals("ERROR", rig.apply(10).getString("status"));
        assertEquals(0, rig.backend.writes);
    }

    @Test public void partialUpdateRollsBackToPriorVoxWeightOnEachPanel() throws Exception {
        Rig rig = new Rig(2);
        rig.apply(10);
        String first = rig.backend.current.get("panel0").toString();
        String second = rig.backend.current.get("panel1").toString();
        rig.backend.failBeforeWrite = 4; // Two initial writes; second new write fails.
        assertEquals("REJECTED", rig.apply(20).getString("status"));
        assertEquals(first, rig.backend.current.get("panel0").toString());
        assertEquals(second, rig.backend.current.get("panel1").toString());
        assertEquals(10, rig.record("panel0").getInt("requestedWeight"));
        assertEquals(10, rig.record("panel1").getInt("requestedWeight"));
        assertFalse(rig.coordinator.settings().getBoolean("recoveryPending"));
    }

    @Test public void timeoutAfterSetterIsReconciledWithoutBlindRepeating() throws Exception {
        Rig rig = new Rig(1);
        rig.backend.failAfterWrite = 1;
        rig.backend.blockProbeAfterFailure = true;
        assertEquals("TIMEOUT", rig.apply(10).getString("status"));
        assertTrue(rig.coordinator.settings().getBoolean("recoveryPending"));
        assertEquals(1, rig.backend.writes);
        rig.backend.blockProbeAfterFailure = false;
        rig.coordinator.checkStatus();
        assertEquals(1, rig.backend.writes);
        assertFalse(rig.coordinator.settings().getBoolean("recoveryPending"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
    }

    @Test public void externalChangeDuringPartialFailureIsNeverRolledBack() throws Exception {
        Rig rig = new Rig(2);
        rig.backend.failBeforeWrite = 2;
        rig.backend.replaceFirstOnFailure = true;
        rig.apply(10);
        assertEquals(77f, nit(rig.backend.current.get("panel0"), 1), 0f);
        assertEquals("external.learning", rig.backend.current.get("panel0").getString("storedPackage"));
        assertEquals(2, rig.backend.writes);
        assertTrue(rig.record("panel0").getBoolean("externallyChanged"));
    }

    @Test public void allSnapshotsAreDurableBeforeFirstMultiDisplayWrite() throws Exception {
        Rig rig = new Rig(2);
        rig.backend.beforeFirstWrite = () -> {
            try {
                JSONObject state = rig.store.load();
                assertEquals(2, state.getJSONObject("records").length());
                assertEquals(2, state.getJSONObject("transaction").getJSONArray("targets").length());
                assertEquals("PREPARED", state.getJSONObject("transaction").getString("phase"));
            } catch (Exception failure) { throw new AssertionError(failure); }
        };
        rig.apply(10);
        assertEquals(2, rig.backend.writes);
    }

    @Test public void unavailableRootDisablesFutureManagementButRetainsPendingRestore() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        rig.backend.denyRoot = true;
        JSONObject result = rig.coordinator.restoreOriginal();
        assertFalse(result.getBoolean("enabled"));
        assertTrue(result.getString("message").contains("Restore is still pending"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
        assertTrue(result.getBoolean("restorePending"));
        assertEquals(1, rig.backend.writes);
    }

    @Test public void failedDisableRollbackReportsAdjustmentStillPresent() throws Exception {
        Rig rig = new Rig(2);
        rig.apply(10);
        rig.backend.failBeforeWrite = 4;
        JSONObject result = rig.coordinator.restoreOriginal();
        assertFalse(result.getBoolean("enabled"));
        assertTrue(result.getBoolean("restorePending"));
        assertTrue(result.getBoolean("recoveryPending"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
        assertTrue(rig.coordinator.checkStatus().getString("message").contains("Restore original is still pending"));
    }

    @Test public void unreadableManagedPanelDoesNotDiscardOwnership() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        rig.backend.current.get("panel0").remove("configuration");
        rig.backend.current.get("panel0").remove("fingerprint");
        rig.backend.current.get("panel0").put("provenance", "UNKNOWN");
        assertEquals("UNSUPPORTED", rig.coordinator.checkStatus().getString("status"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
        assertFalse(rig.record("panel0").getBoolean("externallyChanged"));
        rig.coordinator.restoreOriginal();
        assertEquals(1, rig.backend.writes);
    }

    @Test public void buildChangeCannotReplayOldConfiguration() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        rig.backend.build = "updated/build";
        assertEquals("UNSUPPORTED", rig.apply(20).getString("status"));
        assertEquals("UNSUPPORTED", rig.coordinator.restoreOriginal().getString("status"));
        assertEquals(1, rig.backend.writes);
    }

    @Test public void inactivePanelIsStoredPendingAndKeepsItsOwnCurve() throws Exception {
        Rig rig = new Rig(2);
        rig.backend.current.get("panel1").put("active", false);
        rig.backend.current.get("panel1").put("status", "INACTIVE_PENDING");
        assertEquals("INACTIVE_PENDING", rig.apply(10).getString("status"));
        assertEquals((float) (10 * StrictMath.pow(2, .1)), nit(rig.backend.current.get("panel0"), 1), 0f);
        assertEquals((float) (20 * StrictMath.pow(2, .1)), nit(rig.backend.current.get("panel1"), 1), 0f);
        assertEquals("INACTIVE_PENDING", rig.coordinator.settings().getJSONArray("displays").getJSONObject(1).getString("status"));
    }

    @Test public void nativeLimitedNodeCountAndLatestSnapshotPersistIntoUiAndStatus() throws Exception {
        Rig rig = new Rig(1);
        rig.backend.current.get("panel0").put("minimum", new JSONArray(new double[] {1.5, 8, 30}));
        JSONObject applied = rig.apply(-100);
        assertEquals(2, applied.getJSONArray("displays").getJSONObject(0).getInt("limitedNodes"));
        assertEquals(rig.backend.current.get("panel0").getString("fingerprint"), applied.getJSONArray("displays").getJSONObject(0).getString("fingerprint"));
        assertEquals(2, rig.record("panel0").getJSONObject("verificationEvidence").getInt("limitedNodes"));
        assertEquals(2, rig.coordinator.checkStatus().getJSONArray("displays").getJSONObject(0).getInt("limitedNodes"));
    }

    @Test public void laterActivePanelVerificationUpgradesOnlyManagedPreference() throws Exception {
        Rig rig = new Rig(2);
        assertEquals("READABLE", rig.coordinator.checkStatus().getString("status"));
        rig.backend.current.get("panel1").put("active", false).put("status", "INACTIVE_PENDING");
        rig.apply(10);
        assertEquals("INACTIVE_PENDING", rig.coordinator.checkStatus().getString("status"));
        rig.backend.current.get("panel1").put("active", true).put("status", "ACTIVE_VERIFIED");
        assertEquals("ACTIVE_VERIFIED", rig.coordinator.checkStatus().getString("status"));
        assertEquals(2, rig.backend.writes);
    }

    @Test public void perScreenWeightsAreIndependentAndNeutralRestoresOnlyThatPanel() throws Exception {
        Rig rig = new Rig(2);
        Map<String, Integer> weights = new LinkedHashMap<>();
        weights.put("panel0", -10); weights.put("panel1", 20);
        rig.coordinator.apply(true, false, 0, weights);
        assertEquals((float) (10 * StrictMath.pow(2, -.1)), nit(rig.backend.current.get("panel0"), 1), 0f);
        float other = nit(rig.backend.current.get("panel1"), 1);
        weights.put("panel0", 0);
        rig.coordinator.apply(true, false, 0, weights);
        assertEquals("DEFAULT", rig.backend.current.get("panel0").getString("provenance"));
        assertEquals(other, nit(rig.backend.current.get("panel1"), 1), 0f);
        assertEquals(3, rig.backend.writes);
    }

    @Test public void unsupportedProvenanceAndMissingMinimumNeverWrite() throws Exception {
        Rig unknown = new Rig(1);
        unknown.backend.current.get("panel0").put("provenance", "UNKNOWN");
        assertEquals("UNSUPPORTED", unknown.apply(10).getString("status"));
        assertEquals(0, unknown.backend.writes);
        Rig noMinimum = new Rig(1);
        noMinimum.backend.current.get("panel0").put("minimum", JSONObject.NULL);
        assertEquals("ERROR", noMinimum.apply(-10).getString("status"));
        assertEquals(0, noMinimum.backend.writes);
    }

    @Test public void journalRoundTripPreservesMetadataAndDetectsCorruption() throws Exception {
        Rig rig = new Rig(1);
        rig.backend.setOriginalExplicit("panel0", "learner");
        rig.apply(10);
        JSONObject state = rig.store.load();
        String encoded = BrightnessPreferenceRepository.encode(state);
        assertEquals(BrightnessPreferenceRepository.canonical(state), BrightnessPreferenceRepository.canonical(BrightnessPreferenceRepository.decode(encoded)));
        JSONObject envelope = new JSONObject(encoded);
        envelope.getJSONObject("state").put("weight", 99);
        try { BrightnessPreferenceRepository.decode(envelope.toString()); fail("Expected integrity failure"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("integrity")); }
        JSONObject record = rig.record("panel0");
        record.getJSONObject("unweightedBaseline").getJSONArray("nits").put(1, 11);
        state.getJSONObject("records").put(BrightnessPreferenceRepository.recordKey(42, "panel0"), record);
        try { BrightnessPreferenceRepository.encode(state); fail("Expected baseline rejection"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("baseline")); }
    }

    @Test public void activatedVersion2CannotLoseOrRewriteAnOwnedDefaultRestore() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        int writes = rig.backend.writes;
        rig.backend.current.get("panel0").put("activeV2Store", true);
        JSONObject checked = rig.coordinator.checkStatus();
        assertEquals("UNSUPPORTED", checked.getString("status"));
        assertTrue(checked.getBoolean("recoveryPending"));
        assertTrue(rig.record("panel0").getBoolean("managed"));
        assertEquals("UNSUPPORTED", rig.apply(20).getString("status"));
        assertEquals("UNSUPPORTED", rig.coordinator.restoreOriginal().getString("status"));
        assertEquals(writes, rig.backend.writes);
        rig.backend.current.get("panel0").put("activeV2Store", false);
        rig.coordinator.restoreOriginal();
        assertEquals(writes + 1, rig.backend.writes);
        assertFalse(rig.record("panel0").getBoolean("managed"));
    }

    @Test public void inactivePanelKeepsVerifiedPhysicalProofAcrossPendingApplyAndRestore() throws Exception {
        Rig rig = new Rig(2);
        rig.coordinator.checkStatus();
        assertEquals(2, rig.store.load().getJSONObject("physicalAdapterProofs").length());
        rig.backend.requireInactiveProof = true;
        rig.backend.current.get("panel1").put("active", false).put("mapperMatched", false)
                .put("writeSupported", false).put("restoreSupported", false);
        assertEquals("INACTIVE_PENDING", rig.apply(10).getString("status"));
        assertFalse(rig.record("panel1").getJSONObject("verificationEvidence").getBoolean("mapperMatched"));
        assertEquals(2, rig.store.load().getJSONObject("physicalAdapterProofs").length());
        JSONArray sent = rig.backend.lastRequest.getJSONArray("physicalAdapterProofs");
        assertEquals(1, sent.length());
        assertEquals("panel1", sent.getJSONObject(0).getString("displayId"));
        assertEquals("fixture/build", sent.getJSONObject(0).getString("buildFingerprint"));
        // A new coordinator instance must use the durable proof, not its last pending snapshot.
        BrightnessPreferenceCoordinator reopened = new BrightnessPreferenceCoordinator(rig.store, rig.backend);
        assertEquals("INACTIVE_PENDING", reopened.restoreOriginal().getString("status"));
        assertFalse(rig.record("panel1").getBoolean("managed"));
        assertEquals(4, rig.backend.writes);
    }

    @Test public void oldJournalBootstrapsOnlyVerifiedRecordIdentity() throws Exception {
        Rig rig = new Rig(1);
        rig.apply(10);
        JSONObject old = rig.store.load();
        old.remove("physicalAdapterProofs");
        rig.store.save(old);
        rig.backend.requireInactiveProof = true;
        rig.backend.current.get("panel0").put("active", false).put("mapperMatched", false)
                .put("writeSupported", false).put("restoreSupported", false);
        assertEquals("INACTIVE_PENDING", rig.apply(20).getString("status"));
        JSONObject proof = rig.store.load().getJSONObject("physicalAdapterProofs")
                .getJSONObject(BrightnessPreferenceRepository.recordKey(42, "panel0"));
        assertEquals("fixture/build", proof.getString("buildFingerprint"));
        assertEquals(42, proof.getLong("userSerial"));
        assertEquals(10, proof.getInt("userId"));
        assertEquals(2, rig.backend.writes);
    }

    @Test public void activeSiblingEvidenceCannotAuthorizeAnUnverifiedInactivePanel() throws Exception {
        Rig rig = new Rig(2);
        rig.backend.requireInactiveProof = true;
        rig.backend.current.get("panel1").put("active", false).put("mapperMatched", false)
                .put("writeSupported", false).put("restoreSupported", false);
        assertEquals("UNSUPPORTED", rig.apply(10).getString("status"));
        assertEquals(0, rig.backend.writes);
        assertEquals(1, rig.store.load().getJSONObject("physicalAdapterProofs").length());
    }

    @Test public void changedBuildUserOrAdapterCannotReuseAnInactiveProof() throws Exception {
        for (String changed : new String[]{"build", "user", "serial", "adapter"}) {
            Rig rig = new Rig(1);
            rig.coordinator.checkStatus();
            rig.backend.requireInactiveProof = true;
            rig.backend.current.get("panel0").put("active", false).put("mapperMatched", false)
                    .put("writeSupported", false).put("restoreSupported", false);
            if (changed.equals("build")) rig.backend.build = "different/build";
            if (changed.equals("user")) rig.backend.userId = 11;
            if (changed.equals("serial")) rig.backend.userSerial = 43;
            if (changed.equals("adapter")) rig.backend.adapter = "fixture-v2";
            assertEquals(changed, "UNSUPPORTED", rig.apply(10).getString("status"));
            assertEquals(changed, 0, rig.backend.writes);
            assertEquals(changed, 0, rig.store.load().getJSONObject("physicalAdapterProofs").length());
        }
    }

    @Test public void cachedProofValidationRejectsCorruptionAndDisplayRelabeling() throws Exception {
        Rig rig = new Rig(1);
        rig.coordinator.checkStatus();
        JSONObject clean = rig.store.load();
        String key = BrightnessPreferenceRepository.recordKey(42, "panel0");
        for (String corrupt : new String[]{"mapper", "fingerprint", "display", "fractional-user", "string-user", "overflow-user"}) {
            JSONObject state = BrightnessPreferenceRepository.copy(clean);
            JSONObject proof = state.getJSONObject("physicalAdapterProofs").getJSONObject(key);
            if (corrupt.equals("mapper")) proof.put("mapperMatched", false);
            if (corrupt.equals("fingerprint")) proof.put("configurationFingerprint", "invalid");
            if (corrupt.equals("display")) proof.put("displayId", "different-panel");
            if (corrupt.equals("fractional-user")) proof.put("userId", 10.5);
            if (corrupt.equals("string-user")) proof.put("userId", "10");
            if (corrupt.equals("overflow-user")) proof.put("userId", 4294967306L);
            try { BrightnessPreferenceRepository.encode(state); fail("Corrupted proof accepted: " + corrupt); }
            catch (IllegalStateException expected) { }
        }
    }

    private static float nit(JSONObject snapshot, int node) throws Exception {
        return (float) snapshot.getJSONObject("configuration").getJSONArray("nits").getDouble(node);
    }

    private static final class Rig {
        final MemoryStore store = new MemoryStore();
        final FixtureBackend backend;
        final BrightnessPreferenceCoordinator coordinator;
        Rig(int panels) throws Exception {
            backend = new FixtureBackend(panels);
            coordinator = new BrightnessPreferenceCoordinator(store, backend);
        }
        JSONObject apply(int weight) { return coordinator.apply(true, true, weight, Collections.emptyMap()); }
        JSONObject record(String id) throws Exception {
            return store.load().getJSONObject("records").getJSONObject(BrightnessPreferenceRepository.recordKey(42, id));
        }
    }

    private static final class MemoryStore implements BrightnessPreferenceCoordinator.Store {
        String state;
        boolean failSaves;
        @Override public JSONObject load() throws Exception {
            if (state == null) { state = BrightnessPreferenceRepository.encode(BrightnessPreferenceRepository.freshState()); }
            return BrightnessPreferenceRepository.decode(state);
        }
        @Override public void save(JSONObject value) throws Exception {
            if (failSaves) throw new IOException("fixture durable save failed");
            state = BrightnessPreferenceRepository.encode(value);
        }
    }

    private static final class FixtureBackend implements BrightnessPreferenceCoordinator.Backend {
        final Map<String, JSONObject> current = new LinkedHashMap<>();
        final Map<String, JSONObject> original = new LinkedHashMap<>();
        int writes, operations, failBeforeWrite, failAfterWrite;
        boolean blockProbeAfterFailure, denyRoot, replaceFirstOnFailure;
        boolean requireInactiveProof;
        String build = "fixture/build";
        String adapter = "fixture-v1";
        int userId = 10;
        long userSerial = 42;
        Runnable beforeFirstWrite;
        JSONObject lastRequest;
        FixtureBackend(int panels) throws Exception {
            for (int i = 0; i < panels; i++) {
                JSONObject configuration = configuration(10f * (i + 1));
                JSONObject snapshot = new JSONObject().put("displayId", "panel" + i).put("name", "Panel " + i)
                        .put("active", true).put("provenance", "DEFAULT").put("configuration", configuration)
                        .put("fingerprint", BrightnessConfigurationCodec.fingerprint(configuration)).put("storedPackage", "")
                        .put("minimum", new JSONArray(new double[] {1, 2, 3})).put("writeSupported", true)
                        .put("restoreSupported", true).put("status", "ACTIVE_VERIFIED").put("message", "Fixture mapper accepted");
                snapshot.put("mapperMatched", true);
                provenance(snapshot);
                current.put("panel" + i, snapshot);
                original.put("panel" + i, BrightnessPreferenceRepository.copy(snapshot));
            }
        }

        @Override public JSONObject execute(JSONObject request) throws Exception {
            operations++;
            if ("PROBE".equals(request.getString("op"))) {
                if (denyRoot || (blockProbeAfterFailure && writes > 0)) return response("ROOT_DENIED", "fixture root denied");
                JSONArray displays = new JSONArray();
                for (JSONObject display : current.values()) {
                    JSONObject observed = BrightnessPreferenceRepository.copy(display);
                    if (requireInactiveProof && !observed.optBoolean("active") && !observed.optBoolean("mapperMatched")) {
                        boolean verified = hasProof(request, observed.getString("displayId"));
                        observed.put("writeSupported", verified).put("restoreSupported", verified)
                                .put("status", verified ? "INACTIVE_PENDING" : "READABLE");
                    }
                    displays.put(observed);
                }
                return response("READABLE", "Fixture only").put("userId", userId).put("userSerial", userSerial)
                        .put("buildFingerprint", build).put("adapterVersion", adapter).put("displays", displays);
            }
            if (writes == 0 && beforeFirstWrite != null) beforeFirstWrite.run();
            writes++;
            lastRequest = BrightnessPreferenceRepository.copy(request);
            String id = request.getString("displayId");
            JSONObject before = current.get(id);
            assertEquals(userId, request.getInt("userId"));
            assertEquals(userSerial, request.getLong("userSerial"));
            if (requireInactiveProof && !before.optBoolean("active") && !before.optBoolean("mapperMatched"))
                assertTrue("Inactive mutation requires its scoped durable proof", hasProof(request, id));
            if (!request.getString("expectedFingerprint").equals(before.optString("fingerprint"))
                    || !request.getString("expectedProvenanceFingerprint").equals(before.optString("provenanceFingerprint"))) {
                return response("CHANGED_EXTERNALLY", "Fixture compare failed");
            }
            if (writes == failBeforeWrite) {
                if (replaceFirstOnFailure) replaceExternally("panel0", 77);
                return response("REJECTED", "fixture native rejection");
            }
            String provenance = "APPLY".equals(request.getString("op")) ? "PER_DISPLAY_OVERRIDE" : request.getString("originalProvenance");
            JSONObject configuration = request.isNull("configuration") ? original.get(id).getJSONObject("configuration") : request.getJSONObject("configuration");
            JSONObject after = BrightnessPreferenceRepository.copy(before).put("configuration", BrightnessPreferenceRepository.copy(configuration))
                    .put("fingerprint", BrightnessConfigurationCodec.fingerprint(configuration)).put("provenance", provenance)
                    .put("storedPackage", "DEFAULT".equals(provenance) ? "" : "APPLY".equals(request.getString("op")) ? APP : request.optString("restorePackage", ""));
            provenance(after);
            current.put(id, after);
            if (writes == failAfterWrite) return response("TIMEOUT", "fixture timeout after setter");
            String status = after.optBoolean("active") ? "ACTIVE_VERIFIED" : "INACTIVE_PENDING";
            after.put("status", status);
            return response(status, "Fixture native state matched").put("snapshot", BrightnessPreferenceRepository.copy(after));
        }

        private boolean hasProof(JSONObject request, String displayId) throws Exception {
            JSONArray proofs = request.optJSONArray("physicalAdapterProofs");
            if (proofs == null) return false;
            for (int i = 0; i < proofs.length(); i++) {
                JSONObject proof = proofs.getJSONObject(i);
                if (proof.getString("displayId").equals(displayId) && proof.getBoolean("mapperMatched")
                        && proof.getString("configurationFingerprint").matches("[a-f0-9]{64}")
                        && proof.getString("buildFingerprint").equals(build)
                        && proof.getString("adapterVersion").equals(adapter)
                        && proof.getInt("userId") == userId && proof.getLong("userSerial") == userSerial) return true;
            }
            return false;
        }

        void setOriginalExplicit(String id, String owner) throws Exception {
            JSONObject display = current.get(id);
            display.put("provenance", "PER_DISPLAY_OVERRIDE").put("storedPackage", owner);
            provenance(display);
            original.put(id, BrightnessPreferenceRepository.copy(display));
        }

        void replaceExternally(String id, float nits) throws Exception {
            JSONObject display = current.get(id);
            JSONObject config = configuration(nits).put("description", "Android replacement");
            display.put("configuration", config).put("fingerprint", BrightnessConfigurationCodec.fingerprint(config))
                    .put("provenance", "PER_DISPLAY_OVERRIDE").put("storedPackage", "external.learning");
            provenance(display);
        }

        void provenance(JSONObject snapshot) throws Exception {
            snapshot.put("provenanceFingerprint", BrightnessPreferenceRepository.hash(snapshot.getString("provenance")
                    + "|" + snapshot.getString("fingerprint") + "|" + snapshot.optString("storedPackage", "")));
        }

        static JSONObject response(String status, String message) throws Exception {
            return new JSONObject().put("protocol", 1).put("status", status).put("message", message);
        }

        static JSONObject configuration(float middle) throws Exception {
            return new JSONObject().put("codecVersion", 1).put("lux", new JSONArray(new double[] {0, 10, 100}))
                    .put("nits", new JSONArray(new double[] {2, middle, middle * 10}))
                    .put("description", "Original description").put("collectColor", true).put("modelTimeout", 12345)
                    .put("lowerLuxMultiplier", "NaN").put("upperLuxMultiplier", "0.6")
                    .put("packageCorrections", new JSONObject().put("example.app", new JSONObject().put("scale", 1.1).put("translate", 0.1)))
                    .put("categoryCorrections", new JSONObject().put("3", new JSONObject().put("scale", 0.9).put("translate", -0.1)));
        }
    }
}
