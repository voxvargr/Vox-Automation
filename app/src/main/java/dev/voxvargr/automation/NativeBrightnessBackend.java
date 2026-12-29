package dev.voxvargr.automation;

import android.os.Build;
import android.os.Process;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One request, runtime-owned Binder interfaces, no background management. */
final class NativeBrightnessBackend {
    static final String ADAPTER = "aosp-per-display-v1";
    private Object service;
    private Class<?> api, configurationType;
    private int userId;
    private long userSerial;
    private String dump;
    private JSONArray physicalAdapterProofs = new JSONArray();

    JSONObject execute(JSONObject request) {
        try {
            if (request.getInt("protocol") != 1) return result("UNSUPPORTED", "Unsupported helper protocol");
            if (Process.myUid() != 0) return result("ROOT_DENIED", "Brightness helper did not receive root identity");
            if (Build.VERSION.SDK_INT < 31 || Build.VERSION.SDK_INT > 37)
                return result("UNSUPPORTED", "This Android version has no supported native brightness adapter");
            userId = request.getInt("userId"); userSerial = request.getLong("userSerial");
            if (userId < 0 || userSerial < 0) throw new IllegalArgumentException("Invalid Android user identity");
            physicalAdapterProofs = request.has("physicalAdapterProofs")
                    ? validatePhysicalAdapterProofs(request.getJSONArray("physicalAdapterProofs")) : new JSONArray();
            dump = null;
            validateUser();
            api = Class.forName("android.hardware.display.IDisplayManager");
            configurationType = Class.forName("android.hardware.display.BrightnessConfiguration");
            service = binder("display", api);
            method(api, "getBrightnessConfigurationForDisplay", configurationType, String.class, int.class);
            method(api, "setBrightnessConfigurationForDisplay", void.class, configurationType, String.class, int.class, String.class);
            method(api, "getDisplayInfo", Class.forName("android.view.DisplayInfo"), int.class);
            ArrayList<Panel> panels = panels();
            if (panels.isEmpty()) return result("UNSUPPORTED", "No stable internal display identity was discovered");
            String op = request.getString("op");
            if (op.equals("PROBE")) {
                JSONArray records = new JSONArray();
                for (Panel panel : panels) records.put(snapshot(panel));
                return result("READABLE", "Native brightness inspection complete").put("displays", records);
            }
            String id = request.getString("displayId"); Panel panel = null;
            for (Panel candidate : panels) if (candidate.uniqueId.equals(id)) panel = candidate;
            if (panel == null) return result("UNSUPPORTED", "The requested physical display is no longer mapped");
            JSONObject before = snapshot(panel);
            if (op.equals("SNAPSHOT") || op.equals("VERIFY")) {
                String expected = request.optString("expectedFingerprint", "");
                String status = before.getString("status");
                if (!expected.isEmpty() && !expected.equals(before.optString("fingerprint"))) status = "CHANGED_EXTERNALLY";
                if (request.has("expectedProvenance") && !request.optString("expectedProvenance").equals(before.optString("provenance"))) status = "CHANGED_EXTERNALLY";
                if (request.has("expectedProvenanceFingerprint") && !request.optString("expectedProvenanceFingerprint").equals(before.optString("provenanceFingerprint"))) status = "CHANGED_EXTERNALLY";
                return response(status, before.getString("message"), before);
            }
            if (!op.equals("APPLY") && !op.equals("RESTORE")) return result("UNSUPPORTED", "Unknown helper operation");
            if (!Build.FINGERPRINT.equals(request.optString("buildFingerprint")) || !ADAPTER.equals(request.optString("adapterVersion")))
                return result("UNSUPPORTED", "Android build or brightness adapter changed; capture a fresh baseline");
            if (!matchesExpected(request, before)) return response("CHANGED_EXTERNALLY", "Android updated the brightness curve", before);
            if (!before.optBoolean("writeSupported")) return response("UNSUPPORTED", before.getString("message"), before);
            Object target;
            if (request.isNull("configuration")) {
                if (!op.equals("RESTORE") || !request.optString("originalProvenance").equals("DEFAULT"))
                    return result("REJECTED", "Only a captured original default can remove a Vox override");
                // The global-fallback case is deliberately unsupported: null selects the factory
                // mapper while the effective getter may return a global override.
                if (!before.optBoolean("noGlobalConfiguration")) return response("UNSUPPORTED", "Global brightness fallback cannot be safely restored by this adapter", before);
                if (before.optBoolean("activeV2Store")) return response("UNSUPPORTED", "Android's version-2 store has no verified default-removal restoration route", before);
                target = null;
            } else {
                JSONObject supplied = request.getJSONObject("configuration");
                target = BrightnessConfigurationCodec.rebuild(supplied);
                if (!BrightnessConfigurationCodec.fingerprint(supplied).equals(BrightnessConfigurationCodec.fingerprint(BrightnessConfigurationCodec.capture(target))))
                    return result("REJECTED", "Native configuration reconstruction changed the requested metadata or numeric values");
            }
            String expectedTarget = target == null ? request.optString("originalFingerprint", "")
                    : BrightnessConfigurationCodec.fingerprint(BrightnessConfigurationCodec.capture(target));
            String targetPackage = op.equals("RESTORE") ? request.optString("restorePackage", "") : "dev.voxvargr.automation";
            if (targetPackage.length() > 512 || targetPackage.indexOf('\n') >= 0) return result("REJECTED", "Invalid saved package attribution");
            if (op.equals("RESTORE") && before.optBoolean("activeV2Store")
                    && !v2RestoreAllowed(request.optString("originalProvenance"), targetPackage))
                return response("UNSUPPORTED", "Version-2 restoration requires a complete original per-display override with package attribution", before);
            if (target == null && expectedTarget.length() != 64) return result("REJECTED", "Original default fingerprint is required for restoration");
            // Resolve mapping, user, persistence and effective configuration once more immediately
            // before mutation. Binder has no atomic compare-and-swap; a residual race remains.
            validateUser();
            Panel refreshed = null;
            for (Panel p : panels()) if (p.uniqueId.equals(id)) refreshed = p;
            if (refreshed == null || refreshed.logicalId != panel.logicalId) return result("CHANGED_EXTERNALLY", "Display mapping changed; check status and retry explicitly");
            dump = null;
            JSONObject recheck = snapshot(refreshed);
            if (!recheck.optBoolean("writeSupported") || !matchesExpected(request, recheck))
                return response("CHANGED_EXTERNALLY", "Android updated the brightness curve", recheck);
            if (target == null && !recheck.optBoolean("noGlobalConfiguration"))
                return response("CHANGED_EXTERNALLY", "Android installed a global brightness curve; original default restoration is no longer safe", recheck);
            if (op.equals("RESTORE") && recheck.optBoolean("activeV2Store")
                    && !v2RestoreAllowed(request.optString("originalProvenance"), targetPackage))
                return response("UNSUPPORTED", "The active display store has no verified restoration route for this original state", recheck);
            try {
                method(api, "setBrightnessConfigurationForDisplay", void.class, configurationType, String.class, int.class, String.class)
                        .invoke(service, target, id, userId, targetPackage.isEmpty() ? null : targetPackage);
            } catch (InvocationTargetException rejected) {
                return result("REJECTED", "Android rejected the native brightness configuration: " + shortError(rejected));
            }
            JSONObject after = null;
            // Bounded settle checks account for the display-handler and AtomicFile async write.
            // This is part of one finite requested operation, never a background polling job.
            for (int attempt = 0; attempt < 6; attempt++) {
                if (attempt != 0) Thread.sleep(150);
                validateUser();
                Panel current = null;
                for (Panel p : panels()) if (p.uniqueId.equals(id)) current = p;
                if (current == null) return result("ERROR", "Configuration was submitted; the physical screen is now unmapped. Check status before another action");
                dump = null; after = snapshot(current);
                boolean configMatches = expectedTarget.equals(after.optString("fingerprint"));
                boolean storeMatches = target == null ? after.optString("provenance").equals("DEFAULT")
                        : after.optString("provenance").equals("PER_DISPLAY_OVERRIDE") && after.optString("storedPackage").equals(targetPackage);
                String status = storedVerificationStatus(after.optBoolean("active"), after.optBoolean("autoBrightnessActive"),
                        after.optBoolean("mapperMatched"), after.optBoolean("cachedPhysicalMapperProof"));
                if (configMatches && storeMatches && status != null) {
                    validateUser();
                    Panel finalPanel = null;
                    for (Panel p : panels()) if (p.uniqueId.equals(id)) finalPanel = p;
                    if (finalPanel == null || finalPanel.logicalId != after.optInt("logicalId", -1)
                            || finalPanel.active != after.optBoolean("active")) continue;
                    return response(status, status.equals("ACTIVE_VERIFIED") ? "Android accepted the native brightness curve"
                            : status.equals("STORED") ? "Configuration stored; enable Android adaptive brightness for live verification"
                            : "Configuration stored; live verification pending", after);
                }
            }
            if (after != null && expectedTarget.equals(after.optString("fingerprint")))
                return response("ERROR", "Configuration read back, but durable ownership or live mapper verification is incomplete; check status", after);
            return response("CHANGED_EXTERNALLY", "Brightness configuration changed during verification; check status before another action", after);
        } catch (SecurityException failure) {
            return safeResult("ROOT_DENIED", "Privileged brightness access was denied");
        } catch (Throwable failure) {
            Throwable cause = failure instanceof InvocationTargetException && failure.getCause() != null ? failure.getCause() : failure;
            return safeResult(cause instanceof SecurityException ? "ROOT_DENIED" : "UNSUPPORTED", shortError(cause));
        }
    }

    private JSONObject snapshot(Panel panel) throws Exception {
        JSONObject out = new JSONObject().put("displayId", panel.uniqueId).put("name", panel.name)
                .put("logicalId", panel.logicalId).put("active", panel.active).put("provenance", "UNKNOWN")
                .put("writeSupported", false).put("restoreSupported", false).put("minimum", JSONObject.NULL)
                .put("status", "READABLE").put("message", "Readable native brightness; write support is unverified");
        Object nativeConfig = method(api, "getBrightnessConfigurationForDisplay", configurationType, String.class, int.class).invoke(service, panel.uniqueId, userId);
        if (nativeConfig == null) return out.put("status", "UNSUPPORTED").put("message", "No native brightness configuration is available for this screen");
        JSONObject configuration;
        try { configuration = BrightnessConfigurationCodec.capture(nativeConfig); }
        catch (Exception unsupported) { return out.put("status", "UNSUPPORTED").put("message", "Native brightness metadata cannot be preserved: " + shortError(unsupported)); }
        out.put("configuration", configuration).put("fingerprint", BrightnessConfigurationCodec.fingerprint(configuration));
        try { out.put("minimum", minimum(configuration.getJSONArray("lux"))); }
        catch (Exception unavailable) { out.put("minimumMessage", "Native dimming minimum is unavailable"); }
        BrightnessProvenance provenance;
        try {
            ensureDump();
            provenance = BrightnessProvenance.read(panel.uniqueId, userSerial, configuration);
            boolean activeV2 = BrightnessProvenance.hasActiveV2(dump);
            out.put("activeV2Store", activeV2).put("persistenceSource", activeV2 ? "version-2 with legacy mirror" : "legacy");
            if (activeV2) {
                BrightnessProvenance authoritative = BrightnessProvenance.readV2(panel.uniqueId, userSerial, configuration, dump);
                if (!provenance.token.equals(authoritative.token))
                    throw new IllegalStateException("Authoritative and legacy brightness ownership disagree");
            }
            out.put("provenance", provenance.kind).put("provenanceFingerprint", provenance.token)
                    .put("storedPackage", provenance.packageName == null ? "" : provenance.packageName)
                    .put("noGlobalConfiguration", !provenance.hasGlobal);
        } catch (Exception unknown) {
            if (unknown instanceof BrightnessProvenance.StoreSchemaException)
                out.put("schemaIssues", ((BrightnessProvenance.StoreSchemaException) unknown).paths);
            return out.put("message", "Original brightness ownership is unverified: " + shortError(unknown));
        }
        ensureDump();
        if (!provenance.matchesMemory(dump, panel.uniqueId, userSerial)) {
            JSONObject comparison = BrightnessMemoryDiagnostics.describe(dump, panel.uniqueId, userSerial,
                    provenance.configuration, provenance.packageName, provenance.kind,
                    provenance.globalConfiguration, provenance.globalPackage);
            if ("EXPECTED_EVIDENCE_PRESENT".equals(comparison.optString("code")))
                comparison.put("code", "STRICT_DUMP_LAYOUT_MISMATCH");
            return out.put("provenance", "UNKNOWN").put("memoryComparison", comparison)
                    .put("message", "Brightness service comparison failed: " + comparison.optString("code", "UNKNOWN_COMPARISON")
                            + ". See memoryComparison in diagnostics.");
        }
        out.put("storeDirty", BrightnessProvenance.memoryDirty(dump)).put("ownershipMemoryMatched", true);
        if (out.optBoolean("activeV2Store") && !v2RestoreAllowed(provenance.kind, provenance.packageName))
            return out.put("message", "Android's version-2 store has no verified restoration route for this original brightness state");
        if (provenance.kind.equals("GLOBAL_FALLBACK")) return out.put("message", "This screen follows a global curve; a verified restoration route is unavailable");
        MapperEvidence mapper = mapper(panel.logicalId, nativeConfig.toString());
        boolean mappingStable = false;
        for (Panel current : panels()) if (current.uniqueId.equals(panel.uniqueId)
                && current.logicalId == panel.logicalId && current.active == panel.active) mappingStable = true;
        if (!mappingStable) return out.put("status", "CHANGED_EXTERNALLY").put("message", "Screen mapping changed during verification; check status again");
        out.put("mapperMatched", mapper.matches).put("autoBrightnessActive", mapper.automatic)
                .put("verificationEvidence", mapper.matches ? "Scoped physical mapper configuration equals complete Binder/PDS configuration" : "Live physical mapper has not been verified");
        boolean cachedProof = mapper.cachedProofEligible && inactiveMapperProofMatches(physicalAdapterProofs, Build.FINGERPRINT, ADAPTER,
                userId, userSerial, panel.uniqueId, panel.active);
        out.put("cachedPhysicalMapperProof", cachedProof);
        if (!mapper.matches && !cachedProof) return out.put("message", "Native curve is readable; this firmware's live brightness mapper is unverified");
        if (!mapper.matches) out.put("verificationEvidence", "Physical mapper was previously verified for this physical screen on this build; live acceptance remains pending");
        out.put("writeSupported", true).put("restoreSupported", true)
                .put("status", panel.active && mapper.automatic ? "ACTIVE_VERIFIED" : !panel.active ? "INACTIVE_PENDING" : "STORED")
                .put("message", panel.active && mapper.automatic ? "Native brightness weighting is available" : "Native configuration available; live verification pending on this screen");
        return out;
    }

    private JSONArray minimum(JSONArray lux) throws Exception {
        Class<?> curve = Class.forName("android.hardware.display.Curve");
        Object c = method(api, "getMinimumBrightnessCurve", curve).invoke(service);
        if (c == null) throw new IllegalStateException("No minimum curve");
        float[] x = (float[]) curve.getMethod("getX").invoke(c), y = (float[]) curve.getMethod("getY").invoke(c);
        BrightnessConfigurationCodec.validate(x, y);
        Class<?> spline = Class.forName("android.util.Spline");
        Object s = method(spline, "createSpline", spline, float[].class, float[].class).invoke(null, x, y);
        Method interpolate = method(spline, "interpolate", float.class, float.class);
        float[] values = new float[lux.length()];
        for (int i = 0; i < values.length; i++) values[i] = (Float) interpolate.invoke(s, (float) lux.getDouble(i));
        return BrightnessConfigurationCodec.floats(values);
    }

    private ArrayList<Panel> panels() throws Exception {
        Method ids;
        Object raw;
        try { ids = method(api, "getDisplayIds", int[].class, boolean.class); raw = ids.invoke(service, true); }
        catch (NoSuchMethodException legacy) { ids = method(api, "getDisplayIds", int[].class); raw = ids.invoke(service); }
        int[] numbers = (int[]) raw;
        if (numbers.length > 64) throw new IllegalArgumentException("Display discovery limit exceeded");
        ArrayList<Panel> out = new ArrayList<>(); Set<String> unique = new HashSet<>();
        for (int number : numbers) {
            Object info = method(api, "getDisplayInfo", Class.forName("android.view.DisplayInfo"), int.class).invoke(service, number);
            if (info == null) throw new IllegalStateException("Display mapping changed during discovery");
            if ((Integer) publicField(info, "type") != 1) continue;
            String id = (String) publicField(info, "uniqueId");
            if (id == null || !id.startsWith("local:") || id.length() > 256 || !unique.add(id)) throw new IllegalStateException("Internal physical display identity is ambiguous");
            out.add(new Panel(number, id, String.valueOf(publicField(info, "name")), (Integer) publicField(info, "state") == 2));
        }
        if (out.size() > 8) throw new IllegalArgumentException("Internal display limit exceeded");
        return out;
    }

    private void validateUser() throws Exception {
        Class<?> users = Class.forName("android.os.IUserManager");
        Object manager = binder("user", users);
        Object serial = method(users, "getUserSerialNumber", int.class, int.class).invoke(manager, userId);
        if (((Integer) serial).longValue() != userSerial) throw new IllegalArgumentException("Android user serial changed");
        Class<?> activity = Class.forName("android.app.ActivityManager");
        if ((Integer) method(activity, "getCurrentUser", int.class).invoke(null) != userId)
            throw new IllegalArgumentException("Brightness actions require the app's current Android user");
    }

    private static Object binder(String name, Class<?> type) throws Exception {
        Class<?> ib = Class.forName("android.os.IBinder");
        Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, name);
        if (binder == null || !ib.isInstance(binder)) throw new IllegalStateException(name + " service is unavailable");
        if (!type.getName().equals(ib.getMethod("getInterfaceDescriptor").invoke(binder))) throw new IllegalStateException("Unexpected " + name + " service interface");
        Object proxy = Class.forName(type.getName() + "$Stub").getMethod("asInterface", ib).invoke(null, binder);
        if (!type.isInstance(proxy)) throw new IllegalStateException("Invalid runtime service proxy");
        return proxy;
    }

    private MapperEvidence mapper(int logicalId, String configText) throws Exception {
        ensureDump();
        return mapperEvidence(dump, logicalId, configText);
    }

    private void ensureDump() throws Exception {
        if (dump == null) {
            java.lang.Process child = new ProcessBuilder("/system/bin/dumpsys", "-t", "5", "display").redirectErrorStream(true).start();
            try { dump = new String(BrightnessProvenance.readBounded(child.getInputStream(), 2 * 1024 * 1024), StandardCharsets.UTF_8); }
            finally { child.destroy(); }
        }
    }

    static MapperEvidence mapperEvidence(String text, int logicalId, String configText) {
        String[] blocks = text.split("(?m)^\\s*Display Power Controller:\\s*$");
        String selected = null;
        Pattern id = Pattern.compile("(?m)^\\s*mDisplayId=(\\d+)\\s*$");
        for (int i = 1; i < blocks.length; i++) {
            Matcher match = id.matcher(blocks[i]);
            if (match.find() && Integer.toString(logicalId).equals(match.group(1))) { if (selected != null) return new MapperEvidence(false, false, false); selected = blocks[i]; }
        }
        if (selected == null) return new MapperEvidence(false, false, true);
        String defaultMarker = "Mapper for mode default:";
        String lower = selected.toLowerCase(Locale.ROOT);
        int index = lower.indexOf(defaultMarker.toLowerCase(Locale.ROOT));
        if (index >= 0) {
            String tail = selected.substring(index + defaultMarker.length());
            int next = tail.indexOf("Mapper for mode ");
            selected = tail.substring(0, next < 0 ? tail.length() : next);
        } else if (selected.contains("Mapper for mode")) return new MapperEvidence(false, false, false);
        boolean physical = Pattern.compile("(?m)^\\s*PhysicalMappingStrategy\\s*$").matcher(selected).find();
        boolean unsupportedMapper = false;
        Matcher strategy = Pattern.compile("(?m)^\\s*([A-Za-z0-9_$]+MappingStrategy)\\s*$").matcher(selected);
        while (strategy.find()) if (!strategy.group(1).equals("PhysicalMappingStrategy")) unsupportedMapper = true;
        boolean match = false;
        for (String line : selected.split("\\r?\\n")) if (line.trim().equals("mConfig=" + configText)) match = true;
        // mState is before the mapper section: test against the full selected DPC block.
        boolean automatic = false;
        for (int i = 1; i < blocks.length; i++) {
            Matcher m = id.matcher(blocks[i]);
            if (m.find() && Integer.toString(logicalId).equals(m.group(1)))
                automatic = Pattern.compile("(?m)^\\s*mState=AUTO_BRIGHTNESS_ENABLED\\s*$").matcher(blocks[i]).find()
                        && !Pattern.compile("(?mi)^\\s*Current mode=(?!default\\b).*$").matcher(blocks[i]).find();
        }
        return new MapperEvidence(physical && match && !unsupportedMapper, automatic, !unsupportedMapper);
    }

    private static boolean matchesExpected(JSONObject request, JSONObject actual) {
        if (!request.optString("expectedFingerprint").equals(actual.optString("fingerprint"))) return false;
        String provenance = request.optString("expectedProvenance", "");
        String token = request.optString("expectedProvenanceFingerprint", "");
        return !provenance.isEmpty() && provenance.equals(actual.optString("provenance"))
                && token.length() == 64 && token.equals(actual.optString("provenanceFingerprint"));
    }
    private JSONObject response(String status, String message, JSONObject snapshot) throws Exception {
        JSONObject out = result(status, message);
        if (snapshot != null) out.put("snapshot", snapshot);
        return out;
    }
    private JSONObject result(String status, String message) throws Exception {
        return new JSONObject().put("protocol", 1).put("status", status).put("message", message)
                .put("userId", userId).put("userSerial", userSerial).put("buildFingerprint", Build.FINGERPRINT).put("adapterVersion", ADAPTER);
    }
    private JSONObject safeResult(String status, String message) { try { return result(status, message); } catch (Exception impossible) { return new JSONObject(); } }
    static Method method(Class<?> type, String name, Class<?> returns, Class<?>... parameters) throws NoSuchMethodException {
        Method method = type.getMethod(name, parameters);
        if (!method.getReturnType().equals(returns)) throw new NoSuchMethodException("Unexpected return type for " + name);
        return method;
    }
    static boolean v2RestoreAllowed(String provenance, String packageName) {
        // Reviewed Android 17 delegate wraps a null configuration before persisting;
        // its v2 serializer cannot safely clear that wrapper or write a null package.
        return "PER_DISPLAY_OVERRIDE".equals(provenance) && packageName != null && !packageName.isEmpty();
    }
    static JSONArray validatePhysicalAdapterProofs(JSONArray proofs) throws Exception {
        if (proofs.length() > 16) throw new IllegalArgumentException("Physical brightness proof limit exceeded");
        Set<String> identities = new HashSet<>();
        for (int i = 0; i < proofs.length(); i++) {
            JSONObject proof = proofs.getJSONObject(i);
            String display = proof.getString("displayId"), build = proof.getString("buildFingerprint"),
                    adapter = proof.getString("adapterVersion");
            if (!display.startsWith("local:") || display.length() > 256 || !identities.add(display)
                    || build.isEmpty() || build.length() > 1024 || adapter.isEmpty() || adapter.length() > 128
                    || proof.getInt("userId") < 0 || proof.getLong("userSerial") < 0
                    || !proof.getBoolean("mapperMatched")
                    || !proof.getString("configurationFingerprint").matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Malformed physical brightness compatibility proof");
        }
        return proofs;
    }
    static boolean inactiveMapperProofMatches(JSONArray proofs, String build, String adapter,
                                              int user, long serial, String display, boolean active) throws Exception {
        if (active) return false;
        for (int i = 0; i < proofs.length(); i++) {
            JSONObject proof = proofs.getJSONObject(i);
            if (build.equals(proof.getString("buildFingerprint")) && adapter.equals(proof.getString("adapterVersion"))
                    && user == proof.getInt("userId") && serial == proof.getLong("userSerial")
                    && display.equals(proof.getString("displayId")) && proof.getBoolean("mapperMatched")
                    && proof.getString("configurationFingerprint").matches("[a-f0-9]{64}")) return true;
        }
        return false;
    }
    static String storedVerificationStatus(boolean active, boolean automatic, boolean mapperMatched, boolean cachedProof) {
        // Stored ownership is checked separately. Historical compatibility can never
        // establish live acceptance for a currently active panel.
        if (active) return mapperMatched ? automatic ? "ACTIVE_VERIFIED" : "STORED" : null;
        return mapperMatched || cachedProof ? "INACTIVE_PENDING" : null;
    }
    private static Object publicField(Object object, String name) throws Exception { return object.getClass().getField(name).get(object); }
    private static String shortError(Throwable e) { while (e instanceof InvocationTargetException && e.getCause() != null) e = e.getCause(); String text = e.getClass().getSimpleName() + ": " + e.getMessage(); return text.substring(0, Math.min(text.length(), 480)); }
    static final class MapperEvidence {
        final boolean matches, automatic, cachedProofEligible;
        MapperEvidence(boolean matches, boolean automatic, boolean cachedProofEligible) {
            this.matches = matches; this.automatic = automatic; this.cachedProofEligible = cachedProofEligible;
        }
    }
    private static final class Panel { final int logicalId; final String uniqueId, name; final boolean active; Panel(int id, String uniqueId, String name, boolean active) { logicalId = id; this.uniqueId = uniqueId; this.name = name.length() > 256 ? name.substring(0, 256) : name; this.active = active; } }
}
