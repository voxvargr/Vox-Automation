package dev.voxvargr.automation;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Finite user operations only. No receiver, sensor listener, timer, or automatic reapply. */
final class BrightnessPreferenceCoordinator {
    interface Backend { JSONObject execute(JSONObject request) throws Exception; }
    interface Store { JSONObject load() throws Exception; void save(JSONObject state) throws Exception; }
    private static final Object OPERATION_LOCK = new Object();
    private final Store store;
    private final Backend backend;

    BrightnessPreferenceCoordinator(Context context) {
        this(new BrightnessPreferenceRepository(context), new RootBrightnessTransport(context)::execute);
    }

    BrightnessPreferenceCoordinator(Store store, Backend backend) {
        this.store = store;
        this.backend = backend;
    }

    JSONObject settings() {
        synchronized (OPERATION_LOCK) {
            try { return view(load()); }
            catch (Exception failure) { return error(failure); }
        }
    }

    JSONObject checkStatus() {
        synchronized (OPERATION_LOCK) {
            try {
                JSONObject state = load();
                JSONObject probe = probe(state);
                if (!readable(probe)) return finish(state, probe.optString("status", "ERROR"), probe.optString("message", "Brightness status unavailable"));
                observe(state, probe);
                if (!reconcile(state, probe, false)) return view(state);
                boolean changed = updateOwnership(state, probe);
                if (hasRestorationContextChanged(state)) return finish(state, "UNSUPPORTED", "Vox's existing adjustment remains, but Android changed the underlying brightness fallback. Its recovery snapshot is retained; safe restoration requires resolving that changed context.");
                if (hasUnverifiableManaged(state, probe)) return finish(state, "UNSUPPORTED", "A managed screen could not be read reliably. Its ownership and recovery snapshot are retained; no system change was made.");
                if (changed) return finish(state, "CHANGED_EXTERNALLY", "Android updated the brightness curve. The newer curve is preserved; adopt it to apply a new preference.");
                return finish(state, aggregate(state, probe), statusMessage(state, probe));
            } catch (Exception failure) { return error(failure); }
        }
    }

    JSONObject apply(boolean enabled, boolean linked, int weight, Map<String, Integer> perDisplayWeights) {
        synchronized (OPERATION_LOCK) {
            try {
                BrightnessPreferenceRepository.checkWeight(weight);
                JSONObject weights = new JSONObject();
                if (perDisplayWeights != null) {
                    if (perDisplayWeights.size() > 16) throw new IllegalArgumentException("Too many screen preferences");
                    for (Map.Entry<String, Integer> entry : perDisplayWeights.entrySet()) {
                        if (entry.getKey() == null || entry.getKey().length() > 256 || entry.getValue() == null) throw new IllegalArgumentException("Invalid screen preference");
                        BrightnessPreferenceRepository.checkWeight(entry.getValue());
                        weights.put(entry.getKey(), entry.getValue());
                    }
                }
                JSONObject state = load();
                // Disable stops future management even when root is temporarily unavailable.
                if (!enabled) { state.put("enabled", false); store.save(state); }
                JSONObject probe = probe(state);
                if (!readable(probe)) return finish(state, probe.optString("status", "ERROR"),
                        (!enabled ? "Disabled. Restore is still pending: " : "") + probe.optString("message", "Brightness status unavailable"));
                observe(state, probe);
                if (!reconcile(state, probe, true)) return view(state);
                updateOwnership(state, probe);
                state.put("linked", linked).put("weight", weight).put("perDisplayWeights", weights);
                List<JSONObject> targets = new ArrayList<>();
                Map<String, JSONObject> displays = displays(probe);
                if (enabled && displays.isEmpty()) return finish(state, "UNSUPPORTED", "No supported internal display was discovered");
                String transactionId = UUID.randomUUID().toString();
                for (JSONObject display : displays.values()) {
                    int desired = enabled ? (linked ? weight : weights.optInt(display.getString("displayId"), weight)) : 0;
                    JSONObject record = findRecord(state, probe, display);
                    if (desired == 0) {
                        if (record != null && record.optBoolean("managed")) targets.add(restoreTarget(state, probe, display, record));
                        continue;
                    }
                    if (!display.optBoolean("writeSupported") || !display.optBoolean("restoreSupported")) {
                        return finish(state, "UNSUPPORTED", display.optString("message", "This display is readable but safe apply/restore is unverified"));
                    }
                    if (record == null) {
                        record = capture(state, probe, display);
                        state.getJSONObject("records").put(key(probe, display), record);
                    } else {
                        requireIdentity(record, probe);
                        if (record.optBoolean("restorationContextChanged")) {
                            return finish(state, "UNSUPPORTED", "Vox's existing adjustment remains, but Android changed the underlying brightness fallback. Applying or restoring is blocked until that context can be safely resolved.");
                        }
                        if (record.optBoolean("externallyChanged") || !expected(record, display)) {
                            return finish(state, "CHANGED_EXTERNALLY", "Android updated the brightness curve. Adopt the current curve as a new baseline before applying.");
                        }
                    }
                    if (record.optBoolean("managed") && record.getInt("requestedWeight") == desired) continue;
                    JSONObject configuration = BrightnessPreferenceRepository.copy(record.getJSONObject("unweightedBaseline"));
                    float[] minimum = display.isNull("minimum") ? null : BrightnessPreferenceRepository.floats(display.getJSONArray("minimum"));
                    CurveWeightEngine.Result result = CurveWeightEngine.transform(new CurveWeightEngine.Curve(
                            BrightnessPreferenceRepository.floats(configuration.getJSONArray("lux")),
                            BrightnessPreferenceRepository.floats(configuration.getJSONArray("nits"))), desired, minimum);
                    JSONArray nits = new JSONArray();
                    for (float nit : result.getCurve().getNits()) nits.put((double) nit);
                    String marker = "Vox:" + state.getString("appInstallationId") + ":" + transactionId;
                    configuration.put("nits", nits).put("description", marker);
                    targets.add(target(probe, display, record, "APPLY", configuration,
                            BrightnessConfigurationCodec.fingerprint(configuration), "PER_DISPLAY_OVERRIDE", desired)
                            .put("limitedNodes", result.getFloorClippedCount()).put("ownershipMarker", marker));
                }
                // Saved managed panels must be rediscovered before releasing or updating their state.
                Iterator<String> recordKeys = state.getJSONObject("records").keys();
                while (recordKeys.hasNext()) {
                    JSONObject record = state.getJSONObject("records").getJSONObject(recordKeys.next());
                    if (record.optBoolean("managed") && record.getLong("userSerial") == probe.getLong("userSerial")
                            && !displays.containsKey(record.getString("physicalDisplayUniqueId"))) {
                        return finish(state, "INACTIVE_PENDING", "A previously managed screen is not discoverable. Its snapshot is retained; retry when the screen is available.");
                    }
                }
                if (targets.isEmpty()) {
                    state.put("enabled", enabled);
                    return finish(state, aggregate(state, probe), enabled ? "Preference unchanged; no brightness configuration was rewritten." : "Disabled. No Vox adjustment remains on discovered screens.");
                }
                return transact(state, probe, targets, transactionId, enabled);
            } catch (Exception failure) { return error(failure); }
        }
    }

    JSONObject restoreOriginal() {
        synchronized (OPERATION_LOCK) {
            try {
                JSONObject state = load();
                return apply(false, state.getBoolean("linked"), state.getInt("weight"), weightMap(state.getJSONObject("perDisplayWeights")));
            } catch (Exception failure) { return error(failure); }
        }
    }

    JSONObject adoptCurrentBaseline() {
        synchronized (OPERATION_LOCK) {
            try {
                JSONObject state = load();
                JSONObject probe = probe(state);
                if (!readable(probe)) return finish(state, probe.optString("status", "ERROR"), probe.optString("message", "Brightness status unavailable"));
                observe(state, probe);
                if (!reconcile(state, probe, false)) return view(state);
                Map<String, JSONObject> current = displays(probe);
                if (current.isEmpty()) return finish(state, "UNSUPPORTED", "No internal display can be captured");
                // Validate all displays before changing any baseline or archival record.
                for (JSONObject display : current.values()) {
                    JSONObject record = findRecord(state, probe, display);
                    String description = display.getJSONObject("configuration").optString("description");
                    if ((record != null && display.getString("fingerprint").equals(record.optString("lastInstalledCompleteConfigurationFingerprint")))
                            || description.startsWith("Vox:")) {
                        return finish(state, "REJECTED", "The current curve is already Vox weighted. Restore original before adopting a baseline.");
                    }
                    if (!display.optBoolean("restoreSupported") || "UNKNOWN".equals(display.optString("provenance"))) {
                        return finish(state, "UNSUPPORTED", "Current curve provenance or restoration is unverified");
                    }
                }
                JSONArray history = state.getJSONArray("history");
                if (history.length() + current.size() > 32) return finish(state, "ERROR", "Recovery snapshot archive is full; existing snapshots are preserved");
                for (JSONObject display : current.values()) {
                    JSONObject record = findRecord(state, probe, display);
                    if (record != null) history.put(BrightnessPreferenceRepository.copy(record));
                    state.getJSONObject("records").put(key(probe, display), capture(state, probe, display));
                }
                state.put("enabled", false);
                return finish(state, "READABLE", "Android's current curve is now the unweighted baseline. Previous snapshots are retained. Apply once to use your preference.");
            } catch (Exception failure) { return error(failure); }
        }
    }

    private JSONObject transact(JSONObject state, JSONObject probe, List<JSONObject> targets, String id, boolean enabled) throws Exception {
        JSONArray planned = new JSONArray();
        for (JSONObject target : targets) planned.put(target);
        JSONObject transaction = new JSONObject().put("id", id).put("phase", "PREPARED")
                .put("enabledAfter", enabled).put("targets", planned);
        state.put("transaction", transaction);
        store.save(state); // ALL original snapshots and prepared candidates are durable before the first setter.
        JSONObject last = null;
        try {
            for (int i = 0; i < planned.length(); i++) {
                JSONObject target = planned.getJSONObject(i);
                target.put("phase", "WRITING");
                store.save(state);
                JSONObject response = backend.execute(request(state, probe, target, target.getJSONObject("before")));
                last = response;
                JSONObject observed = snapshot(response);
                if (!successful(response) || !matchesCandidate(target, observed)) {
                    throw new OperationFailure(response.optString("status", "ERROR"), response.optString("message", "Native verification did not match the prepared configuration"));
                }
                target.put("phase", "VERIFIED").put("evidence", observed);
                commitTarget(state, target, observed);
                store.save(state);
            }
            state.put("transaction", JSONObject.NULL).put("enabled", enabled);
            int limited = 0;
            boolean inactive = false, stored = false;
            for (int i = 0; i < planned.length(); i++) {
                JSONObject target = planned.getJSONObject(i);
                limited += target.optInt("limitedNodes");
                String status = target.getJSONObject("evidence").optString("status");
                inactive |= "INACTIVE_PENDING".equals(status);
                stored |= "STORED".equals(status) || "READABLE".equals(status);
            }
            String code = inactive ? "INACTIVE_PENDING" : stored ? "STORED" : last.optString("status", "STORED");
            String message = enabled ? "Preference applied once. Android continues adjusting brightness." : "Original brightness configuration restored. Vox management is disabled.";
            if (limited > 0) message += " Native dimming limits restricted " + limited + " curve nodes.";
            if (inactive) message += " Configuration stored for an inactive screen; live verification is pending.";
            else if (stored) message += " Configuration readback matched; live mapper verification is pending.";
            return finish(state, code, message);
        } catch (Exception failure) {
            transaction.put("phase", "RECOVERY_REQUIRED");
            state.put("lastStatus", "An operation was interrupted. Prepared snapshots are retained for reconciliation.");
            try { store.save(state); } catch (Exception ignored) { /* Previously durable PREPARED journal remains authoritative. */ }
            try {
                JSONObject current = probe(state);
                if (readable(current)) {
                    observe(state, current);
                    // Compensation restores each target's before-state, including a previous Vox weight.
                    compensate(state, current);
                }
            } catch (Exception ignored) { /* Never retry an uncertain setter. Next operation reads and reconciles. */ }
            String code = failure instanceof OperationFailure ? ((OperationFailure) failure).status : "ERROR";
            return finish(state, code, "Brightness change did not complete: " + safeMessage(failure)
                    + (state.isNull("transaction") ? ". Any still-owned partial changes were rolled back." : ". Recovery is pending; no setter will be blindly repeated."));
        }
    }

    private boolean reconcile(JSONObject state, JSONObject probe, boolean permitRollback) throws Exception {
        if (state.isNull("transaction")) return true;
        JSONArray targets = state.getJSONObject("transaction").getJSONArray("targets");
        Map<String, JSONObject> current = displays(probe);
        boolean allBefore = true, allCandidate = true;
        for (int i = 0; i < targets.length(); i++) {
            JSONObject target = targets.getJSONObject(i);
            requireIdentity(target.getJSONObject("recordBefore"), probe);
            JSONObject display = current.get(target.getString("displayId"));
            allBefore &= matchesSnapshot(display, target.getJSONObject("before"));
            allCandidate &= matchesCandidate(target, display);
        }
        if (allCandidate) {
            for (int i = 0; i < targets.length(); i++) {
                JSONObject target = targets.getJSONObject(i);
                commitTarget(state, target, current.get(target.getString("displayId")));
            }
            state.put("enabled", state.getJSONObject("transaction").getBoolean("enabledAfter"));
            state.put("transaction", JSONObject.NULL);
            store.save(state);
            return true;
        }
        if (allBefore) {
            restoreRecordsBefore(state, targets);
            state.put("transaction", JSONObject.NULL);
            store.save(state);
            return true;
        }
        if (permitRollback) compensate(state, probe);
        finish(state, "ERROR", state.isNull("transaction")
                ? "An interrupted multi-screen change was reconciled. Still-owned changes were rolled back; newer Android changes were preserved. Review and apply again."
                : "A previous brightness change is incomplete. Recovery snapshots are retained; Restore original will reconcile it when all screens are available.");
        return false;
    }

    private void compensate(JSONObject state, JSONObject probe) throws Exception {
        if (state.isNull("transaction")) return;
        JSONArray targets = state.getJSONObject("transaction").getJSONArray("targets");
        Map<String, JSONObject> current = displays(probe);
        boolean complete = true;
        for (int i = targets.length() - 1; i >= 0; i--) {
            JSONObject target = targets.getJSONObject(i);
            requireIdentity(target.getJSONObject("recordBefore"), probe);
            JSONObject display = current.get(target.getString("displayId"));
            JSONObject before = target.getJSONObject("before");
            if (matchesSnapshot(display, before)) {
                state.getJSONObject("records").put(target.getString("recordKey"), target.getJSONObject("recordBefore"));
                replaceDisplay(state, display);
            } else if (matchesCandidate(target, display)) {
                JSONObject rollback = BrightnessPreferenceRepository.copy(target).put("op", "RESTORE")
                        .put("targetProvenance", before.getString("provenance"))
                        .put("candidate", "DEFAULT".equals(before.getString("provenance")) ? JSONObject.NULL : before.getJSONObject("configuration"))
                        .put("candidateFingerprint", before.getString("fingerprint"))
                        .put("restorePackage", before.optString("storedPackage", ""));
                target.put("phase", "ROLLING_BACK");
                store.save(state);
                JSONObject response = backend.execute(request(state, probe, rollback, display));
                if (successful(response) && matchesSnapshot(snapshot(response), before)) {
                    state.getJSONObject("records").put(target.getString("recordKey"), target.getJSONObject("recordBefore"));
                    replaceDisplay(state, snapshot(response));
                } else complete = false;
            } else if (reliable(display)) {
                JSONObject record = state.getJSONObject("records").getJSONObject(target.getString("recordKey"));
                record.put("managed", false).put("externallyChanged", true).put("transactionPhase", "CHANGED_EXTERNALLY");
            } else complete = false;
            store.save(state);
        }
        if (complete) { state.put("transaction", JSONObject.NULL); store.save(state); }
    }

    private static void restoreRecordsBefore(JSONObject state, JSONArray targets) throws Exception {
        for (int i = 0; i < targets.length(); i++) {
            JSONObject target = targets.getJSONObject(i);
            state.getJSONObject("records").put(target.getString("recordKey"), target.getJSONObject("recordBefore"));
        }
    }

    private JSONObject restoreTarget(JSONObject state, JSONObject probe, JSONObject display, JSONObject record) throws Exception {
        requireIdentity(record, probe);
        if (!reliable(display)) throw new OperationFailure("UNSUPPORTED", "The managed screen could not be read reliably; its recovery snapshot is retained");
        if (record.optBoolean("restorationContextChanged")) throw new OperationFailure("UNSUPPORTED", "Vox's existing adjustment remains, but Android changed the underlying brightness fallback. The original recovery snapshot is retained; restoration is pending a safe resolution.");
        if (!expected(record, display)) throw new OperationFailure("CHANGED_EXTERNALLY", "Android updated the brightness curve; the newer configuration was preserved");
        if (!display.optBoolean("restoreSupported")) throw new OperationFailure("UNSUPPORTED", "Safe restoration is unverified on this firmware");
        String provenance = record.getString("originalOverrideProvenance");
        Object original = "DEFAULT".equals(provenance) ? JSONObject.NULL : record.getJSONObject("originalCompleteConfiguration");
        return target(probe, display, record, "RESTORE", original, record.getString("originalFingerprint"), provenance, 0)
                .put("restorePackage", record.optString("originalStoredPackage", ""));
    }

    private static JSONObject target(JSONObject probe, JSONObject display, JSONObject record, String op,
                                     Object candidate, String fingerprint, String provenance, int weight) throws Exception {
        return new JSONObject().put("recordKey", key(probe, display)).put("displayId", display.getString("displayId"))
                .put("op", op).put("before", BrightnessPreferenceRepository.copy(display))
                .put("recordBefore", BrightnessPreferenceRepository.copy(record)).put("candidate", candidate)
                .put("candidateFingerprint", fingerprint).put("targetProvenance", provenance)
                .put("weight", weight).put("phase", "PREPARED");
    }

    private static JSONObject request(JSONObject state, JSONObject probe, JSONObject target, JSONObject expected) throws Exception {
        return new JSONObject().put("protocol", 1).put("op", target.getString("op"))
                .put("userId", probe.getInt("userId")).put("userSerial", probe.getLong("userSerial"))
                .put("displayId", target.getString("displayId"))
                .put("buildFingerprint", probe.getString("buildFingerprint"))
                .put("adapterVersion", probe.getString("adapterVersion"))
                .put("physicalAdapterProofs", adapterProofs(state, probe, target.getString("displayId")))
                .put("expectedFingerprint", expected.getString("fingerprint"))
                .put("expectedProvenance", expected.getString("provenance"))
                .put("expectedProvenanceFingerprint", expected.optString("provenanceFingerprint", ""))
                .put("configuration", target.get("candidate"))
                .put("originalProvenance", target.getString("targetProvenance"))
                .put("originalFingerprint", target.getString("candidateFingerprint"))
                .put("restorePackage", target.optString("restorePackage", ""));
    }

    private static void commitTarget(JSONObject state, JSONObject target, JSONObject evidence) throws Exception {
        JSONObject record = state.getJSONObject("records").getJSONObject(target.getString("recordKey"));
        boolean managed = "APPLY".equals(target.getString("op"));
        record.put("managed", managed).put("externallyChanged", false)
                .put("requestedWeight", target.getInt("weight"))
                .put("limitedNodes", managed ? target.optInt("limitedNodes") : 0)
                .put("transactionId", state.getJSONObject("transaction").getString("id"))
                .put("transactionPhase", "COMMITTED").put("verificationEvidence", BrightnessPreferenceRepository.copy(evidence)
                        .put("limitedNodes", managed ? target.optInt("limitedNodes") : 0))
                .put("lastInstalledCompleteConfigurationFingerprint", managed ? target.getString("candidateFingerprint") : "")
                .put("lastInstalledProvenanceFingerprint", managed ? evidence.optString("provenanceFingerprint", "") : "")
                .put("ownershipMarker", managed ? target.getString("ownershipMarker") : "");
        JSONObject display = BrightnessPreferenceRepository.copy(evidence)
                .put("limitedNodes", managed ? target.optInt("limitedNodes") : 0)
                .put("requestedWeight", target.getInt("weight")).put("managed", managed);
        replaceDisplay(state, display);
        rememberAdapterProof(state, record, display);
    }

    private static JSONObject capture(JSONObject state, JSONObject probe, JSONObject display) throws Exception {
        String provenance = display.getString("provenance");
        if (!("DEFAULT".equals(provenance) || "PER_DISPLAY_OVERRIDE".equals(provenance))) {
            throw new OperationFailure("UNSUPPORTED", "Brightness override provenance has no verified restoration route");
        }
        JSONObject configuration = BrightnessPreferenceRepository.copy(display.getJSONObject("configuration"));
        if (!BrightnessConfigurationCodec.fingerprint(configuration).equals(display.getString("fingerprint"))) {
            throw new IllegalStateException("Native snapshot fingerprint mismatch");
        }
        return new JSONObject().put("schemaVersion", 1).put("adapterVersion", probe.getString("adapterVersion"))
                .put("appInstallationId", state.getString("appInstallationId"))
                .put("userId", probe.getInt("userId")).put("userSerial", probe.getLong("userSerial"))
                .put("physicalDisplayUniqueId", display.getString("displayId"))
                .put("buildFingerprint", probe.getString("buildFingerprint")).put("captureTime", System.currentTimeMillis())
                .put("originalOverrideProvenance", provenance).put("originalCompleteConfiguration", configuration)
                .put("originalFingerprint", display.getString("fingerprint"))
                .put("originalProvenanceFingerprint", display.optString("provenanceFingerprint", ""))
                .put("originalStoredPackage", display.optString("storedPackage", ""))
                .put("unweightedBaseline", BrightnessPreferenceRepository.copy(configuration))
                .put("baselineIntegrityFingerprint", display.getString("fingerprint"))
                .put("requestedWeight", 0).put("lastInstalledCompleteConfigurationFingerprint", "")
                .put("ownershipMarker", "").put("transactionId", "").put("transactionPhase", "CAPTURED")
                .put("managed", false).put("externallyChanged", false).put("verificationEvidence", new JSONObject());
    }

    private static void requireIdentity(JSONObject record, JSONObject probe) throws Exception {
        if (record.getInt("userId") != probe.getInt("userId") || record.getLong("userSerial") != probe.getLong("userSerial")
                || !record.getString("buildFingerprint").equals(probe.getString("buildFingerprint"))
                || !record.getString("adapterVersion").equals(probe.getString("adapterVersion"))) {
            throw new OperationFailure("UNSUPPORTED", "Android build, adapter, or user identity changed. Recheck support and explicitly adopt the current curve; old snapshots are preserved.");
        }
    }

    private JSONObject load() throws Exception {
        JSONObject state = store.load();
        BrightnessPreferenceRepository.validateState(state);
        bootstrapAdapterProofs(state);
        return state;
    }

    private JSONObject probe(JSONObject state) throws Exception {
        JSONObject result = backend.execute(new JSONObject().put("protocol", 1).put("op", "PROBE")
                .put("physicalAdapterProofs", adapterProofs(state, null, null)));
        if (result.optInt("protocol", -1) != 1) throw new IllegalStateException("Brightness helper protocol mismatch");
        if (readable(result)) {
            if (result.getInt("userId") < 0 || result.getLong("userSerial") < 0
                    || result.getString("buildFingerprint").isEmpty() || result.getString("adapterVersion").isEmpty()) throw new IllegalStateException("Invalid native user/build identity");
            displays(result);
            retainCurrentAdapterProofs(state, result);
            for (JSONObject display : displays(result).values()) rememberAdapterProof(state, result, display);
            store.save(state);
        }
        return result;
    }

    private static void bootstrapAdapterProofs(JSONObject state) throws Exception {
        if (!state.has("physicalAdapterProofs")) state.put("physicalAdapterProofs", new JSONObject());
        JSONObject proofs = state.getJSONObject("physicalAdapterProofs");
        Iterator<String> keys = state.getJSONObject("records").keys();
        while (keys.hasNext()) {
            JSONObject record = state.getJSONObject("records").getJSONObject(keys.next());
            String key = BrightnessPreferenceRepository.recordKey(record.getLong("userSerial"), record.getString("physicalDisplayUniqueId"));
            if (!proofs.has(key)) rememberAdapterProof(state, record, record.optJSONObject("verificationEvidence"));
        }
    }

    private static void rememberAdapterProof(JSONObject state, JSONObject identity, JSONObject display) throws Exception {
        if (display == null || !Boolean.TRUE.equals(display.opt("mapperMatched")) || !reliable(display)) return;
        String id = display.getString("displayId");
        if (identity.has("physicalDisplayUniqueId") && !id.equals(identity.getString("physicalDisplayUniqueId")))
            throw new IllegalStateException("Physical mapper evidence belongs to another display");
        JSONObject proof = new JSONObject().put("buildFingerprint", identity.getString("buildFingerprint"))
                .put("adapterVersion", identity.getString("adapterVersion"))
                .put("userId", identity.getInt("userId")).put("userSerial", identity.getLong("userSerial"))
                .put("displayId", id).put("mapperMatched", true)
                .put("configurationFingerprint", display.getString("fingerprint"));
        BrightnessPreferenceRepository.validatePhysicalAdapterProof(proof);
        JSONObject proofs = state.getJSONObject("physicalAdapterProofs");
        String key = BrightnessPreferenceRepository.recordKey(proof.getLong("userSerial"), id);
        if (proofs.has(key) || proofs.length() < 16) proofs.put(key, proof);
    }

    private static void retainCurrentAdapterProofs(JSONObject state, JSONObject identity) throws Exception {
        JSONObject current = new JSONObject();
        JSONObject proofs = state.getJSONObject("physicalAdapterProofs");
        Iterator<String> keys = proofs.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject proof = proofs.getJSONObject(key);
            if (adapterIdentityMatches(proof, identity)) current.put(key, proof);
        }
        state.put("physicalAdapterProofs", current);
    }

    private static boolean adapterIdentityMatches(JSONObject proof, JSONObject identity) throws Exception {
        return proof.getInt("userId") == identity.getInt("userId")
                && proof.getLong("userSerial") == identity.getLong("userSerial")
                && proof.getString("buildFingerprint").equals(identity.getString("buildFingerprint"))
                && proof.getString("adapterVersion").equals(identity.getString("adapterVersion"));
    }

    private static JSONArray adapterProofs(JSONObject state, JSONObject identity, String displayId) throws Exception {
        JSONObject proofs = state.getJSONObject("physicalAdapterProofs");
        // An initial read does not know the new OS identity yet. Ambiguous IDs are
        // omitted; the helper independently rejects stale build/user/adapter proofs.
        Map<String, JSONObject> unique = new java.util.LinkedHashMap<>();
        java.util.Set<String> ambiguous = new java.util.HashSet<>();
        Iterator<String> keys = proofs.keys();
        while (keys.hasNext()) {
            JSONObject proof = proofs.getJSONObject(keys.next());
            if (identity != null && !adapterIdentityMatches(proof, identity)) continue;
            String id = proof.getString("displayId");
            if (displayId != null && !displayId.equals(id)) continue;
            if (unique.put(id, proof) != null) ambiguous.add(id);
        }
        JSONArray result = new JSONArray();
        for (Map.Entry<String, JSONObject> entry : unique.entrySet())
            if (!ambiguous.contains(entry.getKey())) result.put(BrightnessPreferenceRepository.copy(entry.getValue()));
        return result;
    }

    private static Map<String, JSONObject> displays(JSONObject probe) throws Exception {
        JSONArray array = probe.getJSONArray("displays");
        if (array.length() > 16) throw new IllegalStateException("Too many internal displays");
        Map<String, JSONObject> result = new java.util.LinkedHashMap<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject display = array.getJSONObject(i);
            String id = display.getString("displayId");
            if (id.isEmpty() || id.length() > 256 || result.put(id, display) != null) throw new IllegalStateException("Ambiguous physical display identity");
        }
        return result;
    }

    private static String key(JSONObject probe, JSONObject display) throws Exception {
        return BrightnessPreferenceRepository.recordKey(probe.getLong("userSerial"), display.getString("displayId"));
    }

    private static JSONObject findRecord(JSONObject state, JSONObject probe, JSONObject display) throws Exception {
        return state.getJSONObject("records").optJSONObject(key(probe, display));
    }

    private static boolean expected(JSONObject record, JSONObject display) throws Exception {
        boolean configurationMatches = record.optBoolean("managed")
                ? matches(display, record.getString("lastInstalledCompleteConfigurationFingerprint"), "PER_DISPLAY_OVERRIDE")
                : matches(display, record.getString("originalFingerprint"), record.getString("originalOverrideProvenance"));
        String expectedProvenance = record.optBoolean("managed") ? record.optString("lastInstalledProvenanceFingerprint", "")
                : record.optString("originalProvenanceFingerprint", "");
        return configurationMatches && expectedProvenance.equals(display.optString("provenanceFingerprint", ""));
    }

    private static boolean updateOwnership(JSONObject state, JSONObject probe) throws Exception {
        boolean changed = false;
        for (JSONObject display : displays(probe).values()) {
            JSONObject record = findRecord(state, probe, display);
            if (record != null && record.optBoolean("managed") && reliable(display) && !expected(record, display)) {
                if (ownedConfiguration(record, display)) {
                    // A changed global fallback affects restoration safety without removing
                    // the per-display override Vox still demonstrably owns.
                    record.put("restorationContextChanged", true).put("transactionPhase", "RESTORE_CONTEXT_CHANGED");
                } else {
                    record.put("managed", false).put("externallyChanged", true)
                            .put("restorationContextChanged", false).put("transactionPhase", "CHANGED_EXTERNALLY");
                    changed = true;
                }
            } else if (record != null && record.optBoolean("managed") && reliable(display) && expected(record, display)) {
                boolean unsupportedStore = display.optBoolean("activeV2Store")
                        && !NativeBrightnessBackend.v2RestoreAllowed(record.optString("originalOverrideProvenance"),
                        record.optString("originalStoredPackage", ""));
                record.put("restorationContextChanged", unsupportedStore);
                if (unsupportedStore) record.put("transactionPhase", "RESTORE_CONTEXT_CHANGED");
            }
            if (record != null && record.optBoolean("externallyChanged")) changed = true;
        }
        observe(state, probe);
        return changed;
    }

    private static boolean hasUnverifiableManaged(JSONObject state, JSONObject probe) throws Exception {
        Map<String, JSONObject> observed = displays(probe);
        Iterator<String> keys = state.getJSONObject("records").keys();
        while (keys.hasNext()) {
            JSONObject record = state.getJSONObject("records").getJSONObject(keys.next());
            if (record.getLong("userSerial") == probe.getLong("userSerial") && record.optBoolean("managed")
                    && !reliable(observed.get(record.getString("physicalDisplayUniqueId")))) return true;
        }
        return false;
    }

    private static boolean ownedConfiguration(JSONObject record, JSONObject display) throws Exception {
        return matches(display, record.getString("lastInstalledCompleteConfigurationFingerprint"), "PER_DISPLAY_OVERRIDE")
                && "dev.voxvargr.automation".equals(display.optString("storedPackage"))
                && record.getString("ownershipMarker").equals(display.getJSONObject("configuration").optString("description"));
    }

    private static boolean hasRestorationContextChanged(JSONObject state) throws Exception {
        Iterator<String> keys = state.getJSONObject("records").keys();
        while (keys.hasNext()) {
            JSONObject record = state.getJSONObject("records").getJSONObject(keys.next());
            if (record.optBoolean("managed") && record.optBoolean("restorationContextChanged")) return true;
        }
        return false;
    }

    private static boolean reliable(JSONObject display) throws Exception {
        return display != null && display.optJSONObject("configuration") != null
                && display.optString("fingerprint").matches("[a-f0-9]{64}")
                && !"UNKNOWN".equals(display.optString("provenance", "UNKNOWN"))
                && display.optString("fingerprint").equals(BrightnessConfigurationCodec.fingerprint(display.getJSONObject("configuration")));
    }

    private static boolean matches(JSONObject display, String fingerprint, String provenance) {
        return display != null && fingerprint.equals(display.optString("fingerprint")) && provenance.equals(display.optString("provenance"));
    }

    private static boolean matchesCandidate(JSONObject target, JSONObject display) throws Exception {
        if (!matches(display, target.getString("candidateFingerprint"), target.getString("targetProvenance"))) return false;
        if ("PER_DISPLAY_OVERRIDE".equals(target.getString("targetProvenance"))) {
            String expectedPackage = "APPLY".equals(target.getString("op")) ? "dev.voxvargr.automation" : target.optString("restorePackage", "");
            return expectedPackage.equals(display.optString("storedPackage", ""));
        }
        return true;
    }

    private static boolean matchesSnapshot(JSONObject observed, JSONObject expected) throws Exception {
        return matches(observed, expected.getString("fingerprint"), expected.getString("provenance"))
                && expected.optString("provenanceFingerprint", "").equals(observed.optString("provenanceFingerprint", ""));
    }

    private static JSONObject snapshot(JSONObject response) {
        JSONObject snapshot = response.optJSONObject("snapshot");
        return snapshot == null ? response : snapshot;
    }

    private static boolean successful(JSONObject response) {
        String status = response.optString("status");
        return "ACTIVE_VERIFIED".equals(status) || "STORED".equals(status) || "INACTIVE_PENDING".equals(status);
    }

    private static boolean readable(JSONObject response) {
        return response.has("displays") && !"ROOT_DENIED".equals(response.optString("status"))
                && !"TIMEOUT".equals(response.optString("status")) && !"ERROR".equals(response.optString("status"));
    }

    private static void observe(JSONObject state, JSONObject probe) throws Exception {
        JSONArray observed = new JSONArray(probe.getJSONArray("displays").toString());
        state.put("displays", observed);
        for (int i = 0; i < observed.length(); i++) {
            JSONObject display = observed.getJSONObject(i);
            JSONObject record = findRecord(state, probe, display);
            if (record != null) display.put("limitedNodes", record.optBoolean("managed") ? record.optInt("limitedNodes") : 0)
                    .put("requestedWeight", record.optInt("requestedWeight")).put("managed", record.optBoolean("managed"));
        }
    }

    private static void replaceDisplay(JSONObject state, JSONObject display) throws Exception {
        JSONArray observed = state.getJSONArray("displays");
        for (int i = 0; i < observed.length(); i++) {
            if (display.getString("displayId").equals(observed.getJSONObject(i).getString("displayId"))) {
                observed.put(i, BrightnessPreferenceRepository.copy(display));
                return;
            }
        }
    }

    private static String aggregate(JSONObject state, JSONObject probe) throws Exception {
        boolean pending = false, stored = false, supported = false;
        int managed = 0;
        for (JSONObject display : displays(probe).values()) {
            String status = display.optString("status");
            supported |= !"UNSUPPORTED".equals(status);
            JSONObject record = findRecord(state, probe, display);
            if (record != null && record.optBoolean("managed") && reliable(display) && expected(record, display)) {
                managed++;
                pending |= !display.optBoolean("active") || "INACTIVE_PENDING".equals(status);
                stored |= !"ACTIVE_VERIFIED".equals(status);
            }
        }
        if (!supported) return "UNSUPPORTED";
        if (managed > 0) return pending ? "INACTIVE_PENDING" : stored || restorationPending(state) ? "STORED" : "ACTIVE_VERIFIED";
        return "READABLE";
    }

    private static String statusMessage(JSONObject state, JSONObject probe) throws Exception {
        if (restorationPending(state)) return "Vox management is disabled or neutral, but an earlier adjustment remains. Restore original is still pending. "
                + probe.optString("message", "Brightness status checked.");
        if (!state.optBoolean("enabled")) return "Disabled. " + probe.optString("message", "Brightness status checked.");
        return probe.optString("message", "Preference status checked. Android continues adjusting brightness.");
    }

    private JSONObject finish(JSONObject state, String status, String message) throws Exception {
        state.put("lastStatusCode", status).put("lastStatus", message);
        store.save(state);
        return view(state);
    }

    private static JSONObject view(JSONObject state) throws Exception {
        return new JSONObject().put("enabled", state.getBoolean("enabled")).put("linked", state.getBoolean("linked"))
                .put("weight", state.getInt("weight")).put("perDisplayWeights", state.getJSONObject("perDisplayWeights"))
                .put("displays", state.getJSONArray("displays")).put("lastStatus", state.getString("lastStatus"))
                .put("status", state.getString("lastStatusCode")).put("message", state.getString("lastStatus"))
                .put("restorePending", restorationPending(state))
                .put("recoveryPending", !state.isNull("transaction") || restorationPending(state) || hasRestorationContextChanged(state));
    }

    private static boolean restorationPending(JSONObject state) throws Exception {
        Iterator<String> keys = state.getJSONObject("records").keys();
        while (keys.hasNext()) {
            JSONObject record = state.getJSONObject("records").getJSONObject(keys.next());
            int desired = state.getBoolean("linked") ? state.getInt("weight")
                    : state.getJSONObject("perDisplayWeights").optInt(record.getString("physicalDisplayUniqueId"), state.getInt("weight"));
            if (record.optBoolean("managed") && (!state.getBoolean("enabled") || desired == 0)) return true;
        }
        return false;
    }

    private static Map<String, Integer> weightMap(JSONObject values) throws Exception {
        Map<String, Integer> result = new HashMap<>();
        Iterator<String> keys = values.keys();
        while (keys.hasNext()) { String key = keys.next(); result.put(key, values.getInt(key)); }
        return result;
    }

    private JSONObject error(Exception failure) {
        try {
            String status = failure instanceof OperationFailure ? ((OperationFailure) failure).status : "ERROR";
            try {
                JSONObject state = load();
                state.put("lastStatusCode", status).put("lastStatus", safeMessage(failure));
                return view(state);
            } catch (Exception unreadable) { /* A corrupt journal never creates a replacement state. */ }
            return new JSONObject().put("status", status).put("message", safeMessage(failure))
                    .put("lastStatus", "Brightness state unavailable; Android may retain an earlier adjustment. " + safeMessage(failure))
                    .put("enabled", false).put("enabledKnown", false).put("linked", true)
                    .put("weight", 0).put("perDisplayWeights", new JSONObject()).put("displays", new JSONArray())
                    .put("recoveryPending", true);
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    private static String safeMessage(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.isEmpty()) message = failure.getClass().getSimpleName();
        return message.length() > 600 ? message.substring(0, 600) : message;
    }

    private static final class OperationFailure extends Exception {
        final String status;
        OperationFailure(String status, String message) { super(message); this.status = status; }
    }
}
