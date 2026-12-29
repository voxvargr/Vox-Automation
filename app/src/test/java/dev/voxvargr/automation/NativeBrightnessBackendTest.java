package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import java.util.HashSet;
import static org.junit.Assert.*;

/** Pure policy/fixture checks. These are deliberately not Android/OEM compatibility evidence. */
public class NativeBrightnessBackendTest {
    @Test public void inactiveProofIsScopedToPhysicalScreenAndExactPlatformIdentity() throws Exception {
        JSONArray proofs = NativeBrightnessBackend.validatePhysicalAdapterProofs(new JSONArray().put(physicalProof("local:cover")));
        assertTrue(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "fixture-adapter", 0, 42, "local:cover", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "other/build", "fixture-adapter", 0, 42, "local:cover", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "other-adapter", 0, 42, "local:cover", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "fixture-adapter", 1, 42, "local:cover", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "fixture-adapter", 0, 43, "local:cover", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "fixture-adapter", 0, 42, "local:inner", false));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(proofs, "fixture/build", "fixture-adapter", 0, 42, "local:cover", true));
        assertFalse(NativeBrightnessBackend.inactiveMapperProofMatches(new JSONArray(), "fixture/build", "fixture-adapter", 0, 42, "local:cover", false));
    }

    @Test public void malformedOrAmbiguousPhysicalProofCannotGrantCompatibility() throws Exception {
        for (JSONObject invalid : new JSONObject[]{physicalProof("local:cover").put("mapperMatched", false),
                physicalProof("local:cover").put("configurationFingerprint", "not-a-fingerprint"),
                physicalProof("local:cover").put("userSerial", -1), physicalProof("local:cover").put("buildFingerprint", "")}) {
            try { NativeBrightnessBackend.validatePhysicalAdapterProofs(new JSONArray().put(invalid)); fail(); }
            catch (IllegalArgumentException expected) { }
        }
        try { NativeBrightnessBackend.validatePhysicalAdapterProofs(new JSONArray().put(physicalProof("local:cover")).put(physicalProof("local:cover"))); fail(); }
        catch (IllegalArgumentException expected) { }
        JSONArray excessive = new JSONArray();
        for (int i = 0; i < 17; i++) excessive.put(physicalProof("local:" + i));
        try { NativeBrightnessBackend.validatePhysicalAdapterProofs(excessive); fail(); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void cachedCompatibilityNeverSubstitutesForActiveMapperAcceptance() {
        assertNull(NativeBrightnessBackend.storedVerificationStatus(true, true, false, true));
        assertNull(NativeBrightnessBackend.storedVerificationStatus(true, false, false, true));
        assertEquals("ACTIVE_VERIFIED", NativeBrightnessBackend.storedVerificationStatus(true, true, true, false));
        assertEquals("STORED", NativeBrightnessBackend.storedVerificationStatus(true, false, true, true));
        assertEquals("INACTIVE_PENDING", NativeBrightnessBackend.storedVerificationStatus(false, false, false, true));
        assertEquals("INACTIVE_PENDING", NativeBrightnessBackend.storedVerificationStatus(false, false, true, false));
        assertNull(NativeBrightnessBackend.storedVerificationStatus(false, false, false, false));
    }

    @Test public void explicitUnsupportedOrAmbiguousMapperCannotUseCachedCompatibility() {
        assertFalse(NativeBrightnessBackend.mapperEvidence(panel(3, false, "SimpleMappingStrategy", "curve-a"), 3, "curve-a").cachedProofEligible);
        assertFalse(NativeBrightnessBackend.mapperEvidence(panel(3, false, "VendorMappingStrategy", "curve-a"), 3, "curve-a").cachedProofEligible);
        assertFalse(NativeBrightnessBackend.mapperEvidence(panel(3, false, "PhysicalMappingStrategy", "curve-a")
                + panel(3, false, "PhysicalMappingStrategy", "curve-b"), 3, "curve-a").cachedProofEligible);
        NativeBrightnessBackend.MapperEvidence stale = NativeBrightnessBackend.mapperEvidence(panel(3, false, "PhysicalMappingStrategy", "old-default"), 3, "stored-curve");
        assertFalse(stale.matches);
        assertTrue(stale.cachedProofEligible);
        assertTrue(NativeBrightnessBackend.mapperEvidence(panel(0, true, "PhysicalMappingStrategy", "inner"), 3, "cover").cachedProofEligible);
    }

    private static JSONObject physicalProof(String display) throws Exception {
        return new JSONObject().put("buildFingerprint", "fixture/build").put("adapterVersion", "fixture-adapter")
                .put("userId", 0).put("userSerial", 42).put("displayId", display).put("mapperMatched", true)
                .put("configurationFingerprint", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
    }

    @Test public void version2RestorationRequiresAnAttributedExplicitOverride() {
        assertTrue(NativeBrightnessBackend.v2RestoreAllowed("PER_DISPLAY_OVERRIDE", "native.fixture"));
        assertFalse(NativeBrightnessBackend.v2RestoreAllowed("PER_DISPLAY_OVERRIDE", null));
        assertFalse(NativeBrightnessBackend.v2RestoreAllowed("PER_DISPLAY_OVERRIDE", ""));
        for (String kind : new String[]{"DEFAULT", "GLOBAL_FALLBACK", "UNKNOWN"})
            assertFalse(NativeBrightnessBackend.v2RestoreAllowed(kind, "native.fixture"));
    }
    @Test public void fingerprintsIgnoreObjectOrderingButIncludeFullMetadata() throws Exception {
        JSONObject a = new JSONObject("{\"description\":null,\"lux\":[0,10],\"nits\":[1,2],\"packageCorrections\":{\"a\":{\"scale\":1,\"translate\":0}},\"modelTimeout\":42}");
        JSONObject b = new JSONObject("{\"modelTimeout\":42,\"packageCorrections\":{\"a\":{\"translate\":0,\"scale\":1}},\"nits\":[1,2],\"lux\":[0,10],\"description\":null}");
        assertEquals(BrightnessConfigurationCodec.fingerprint(a), BrightnessConfigurationCodec.fingerprint(b));
        b.put("description", "Vox:owner:transaction");
        assertNotEquals(BrightnessConfigurationCodec.fingerprint(a), BrightnessConfigurationCodec.fingerprint(b));
        b.put("description", JSONObject.NULL).put("modelTimeout", 43);
        assertNotEquals(BrightnessConfigurationCodec.fingerprint(a), BrightnessConfigurationCodec.fingerprint(b));
        b.put("modelTimeout", 42).getJSONObject("packageCorrections").getJSONObject("a").put("scale", 1.1);
        assertNotEquals(BrightnessConfigurationCodec.fingerprint(a), BrightnessConfigurationCodec.fingerprint(b));
    }

    @Test public void curveRejectsInvalidCoordinatesAndNumericOverflow() throws Exception {
        BrightnessConfigurationCodec.validate(new float[]{0, 10}, new float[]{1, 2});
        badCurve(new float[]{1, 10}, new float[]{1, 2});
        badCurve(new float[]{0, 10, 10}, new float[]{1, 2, 3});
        badCurve(new float[]{0, 10}, new float[]{2, 1});
        badCurve(new float[]{0, 10}, new float[]{1, Float.POSITIVE_INFINITY});
        badCurve(new float[]{0, Float.NaN}, new float[]{1, 2});
        try { BrightnessConfigurationCodec.array(new JSONArray().put(Double.MAX_VALUE)); fail(); }
        catch (IllegalArgumentException expected) { }
        try { BrightnessConfigurationCodec.array(new JSONArray()); fail(); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void nativeShapeRejectsUnknownInstanceFieldsButIgnoresConstants() {
        BrightnessConfigurationCodec.requireShape(KnownShape.class, new HashSet<>(Arrays.asList("lux", "nits")));
        try { BrightnessConfigurationCodec.requireShape(NewShape.class, new HashSet<>(Arrays.asList("lux", "nits"))); fail(); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void runtimeMethodResolutionChecksExactReturnsAndArguments() throws Exception {
        assertNotNull(NativeBrightnessBackend.method(Api.class, "read", int[].class, boolean.class));
        try { NativeBrightnessBackend.method(Api.class, "read", Object.class, boolean.class); fail(); }
        catch (NoSuchMethodException expected) { }
        try { NativeBrightnessBackend.method(Api.class, "read", int[].class); fail(); }
        catch (NoSuchMethodException expected) { }
    }

    @Test public void mapperEvidenceIsScopedToLogicalPanelAndCurrentConfiguration() {
        String fixture = panel(0, true, "PhysicalMappingStrategy", "curve-a")
                + panel(1, false, "PhysicalMappingStrategy", "curve-b");
        NativeBrightnessBackend.MapperEvidence a = NativeBrightnessBackend.mapperEvidence(fixture, 0, "curve-a");
        assertTrue(a.matches); assertTrue(a.automatic);
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture, 1, "curve-a").matches);
        NativeBrightnessBackend.MapperEvidence b = NativeBrightnessBackend.mapperEvidence(fixture, 1, "curve-b");
        assertTrue(b.matches); assertFalse(b.automatic);
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture, 9, "curve-a").matches);
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture + panel(0, true, "PhysicalMappingStrategy", "curve-a"), 0, "curve-a").matches);
    }

    @Test public void simpleMapperOrDefaultConfigOrIdleModeCannotClaimLiveVerification() {
        assertFalse(NativeBrightnessBackend.mapperEvidence(panel(0, true, "SimpleMappingStrategy", "curve-a"), 0, "curve-a").matches);
        String fixture = panel(0, true, "PhysicalMappingStrategy", "different") + "  mDefaultConfig=curve-a\n";
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture, 0, "curve-a").matches);
        fixture = panel(0, true, "PhysicalMappingStrategy", "curve-a").replace("Current mode=default", "Current mode=idle");
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture, 0, "curve-a").automatic);
        fixture = panel(0, true, "PhysicalMappingStrategy", "other")
                + "Mapper for mode idle:\nPhysicalMappingStrategy\n  mConfig=curve-a\n";
        assertFalse(NativeBrightnessBackend.mapperEvidence(fixture, 0, "curve-a").matches);
    }

    private static String panel(int id, boolean automatic, String mapper, String config) {
        return "Display Power Controller:\n-------------------------\n  mDisplayId=" + id
                + "\nAutomatic Brightness Controller Configuration:\n  mState=" + (automatic ? "AUTO_BRIGHTNESS_ENABLED" : "AUTO_BRIGHTNESS_OFF_DUE_TO_DISPLAY_STATE")
                + "\nCurrent mode=default\nMapper for mode default:\n" + mapper + "\n  mConfig=" + config + "\n";
    }
    private static void badCurve(float[] x, float[] y) {
        try { BrightnessConfigurationCodec.validate(x, y); fail(); } catch (IllegalArgumentException expected) { }
    }
    static class KnownShape { static final int VERSION = 1; float[] lux, nits; }
    static class NewShape { float[] lux, nits; int unknownMeaningfulMetadata; }
    interface Api { int[] read(boolean includeInactive); }
}
