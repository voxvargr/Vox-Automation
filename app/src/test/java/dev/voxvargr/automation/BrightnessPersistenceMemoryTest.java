package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;
import java.lang.reflect.Constructor;
import static org.junit.Assert.*;

/** Persistence dump scoping fixtures only, not evidence of a particular phone's store. */
public class BrightnessPersistenceMemoryTest {
    private static final String END = "Display Window Policy Controllers:\n";

    @Test public void exactOldAndRenamedLegacyHeadersAreRecognized() {
        for (String header : new String[]{"PersistentDataStore:", "LegacyPersistentDataStore:"}) {
            String body = legacy(header, "", "");
            assertEquals(body, BrightnessProvenance.legacyMemoryBlock("Service preamble\n" + body + END + "Later section\n"));
            assertFalse(BrightnessProvenance.hasActiveV2(body + END));
        }
        String indented = " \tLegacyPersistentDataStore:\r\n" + "  legacy-only-value\r\n";
        assertEquals(indented, BrightnessProvenance.legacyMemoryBlock(indented + " \tDisplay Window Policy Controllers:\r\n"));
    }

    @Test public void activeV2AndLegacyBlocksAreNeverConflated() {
        String modern = "PersistentDataStore:\n  v2-only-value\n  DisplayStates:\n    v2-only-display\n";
        String old = legacy("LegacyPersistentDataStore:", "", "");
        String dump = modern + old + END;
        String selected = BrightnessProvenance.legacyMemoryBlock(dump);
        assertTrue(BrightnessProvenance.hasActiveV2(dump));
        assertEquals(old, selected);
        assertFalse(selected.contains("v2-only-value"));
        assertFalse(selected.contains("v2-only-display"));
    }

    @Test public void duplicateAndOutOfOrderPersistenceHeadersAreRejected() {
        reject("PersistentDataStore:\nPersistentDataStore:\n" + END);
        reject("LegacyPersistentDataStore:\nLegacyPersistentDataStore:\n" + END);
        reject("LegacyPersistentDataStore:\nPersistentDataStore:\n" + END);
        reject("PersistentDataStore:\nLegacyPersistentDataStore:\nPersistentDataStore:\n" + END);
    }

    @Test public void embeddedNamesAndMissingSectionBoundariesAreRejected() {
        reject("SomeLegacyPersistentDataStore:\n" + END);
        reject("prefix PersistentDataStore:\n" + END);
        reject("PersistentDataStore: unrelated text\n" + END);
        reject("PersistentDataStore:\nNo known following boundary\n");
        reject(END + "LegacyPersistentDataStore:\n");
        reject("No persistence section\n" + END);
    }

    @Test public void hdrAndManualBrightnessValuesDoNotInventCurveOverrides() throws Exception {
        BrightnessProvenance originalDefault = originalDefault();
        for (String header : new String[]{"PersistentDataStore:", "LegacyPersistentDataStore:"}) {
            String dump = legacy(header, "", "") + END;
            assertTrue(originalDefault.matchesMemory(dump, "local:fixture", 10));
            assertTrue(originalDefault.matchesMemory(dump.replace("HdrPreference=0", "HdrPreference=1"), "local:fixture", 10));
            assertTrue(originalDefault.matchesMemory(dump.replace("User: 10 Value: 0.18", "User: 11 Value: 0.47"), "local:fixture", 10));
        }
    }

    @Test public void perDisplayOrGlobalCurveUserCannotProveDefault() throws Exception {
        BrightnessProvenance originalDefault = originalDefault();
        for (String header : new String[]{"PersistentDataStore:", "LegacyPersistentDataStore:"}) {
            assertFalse(originalDefault.matchesMemory(legacy(header, "      User 10:\n        BrightnessConfiguration{fixture}\n", "") + END, "local:fixture", 10));
            assertFalse(originalDefault.matchesMemory(legacy(header, "", "    User 10:\n      BrightnessConfiguration{fixture}\n") + END, "local:fixture", 10));
            assertTrue(originalDefault.matchesMemory(legacy(header, "", "") .replace("mDirty=false", "mDirty=true") + END, "local:fixture", 10));
            assertFalse(originalDefault.matchesMemory(legacy(header, "", "") .replace("mLoaded=true", "mLoaded=false") + END, "local:fixture", 10));
        }
    }

    @Test public void stateFlagsMustBeUniqueAnchoredFields() throws Exception {
        BrightnessProvenance originalDefault = originalDefault();
        String base = legacy("LegacyPersistentDataStore:", "", "") + END;
        for (String malformed : new String[]{base.replace("  mLoaded=true\n", ""),
                base.replace("  mDirty=false\n", ""), base.replace("  mLoaded=true", "  mLoaded=true\n  mLoaded=false"),
                base.replace("  mDirty=false", "  mDirty=false\n  mDirty=true")}) {
            try { originalDefault.matchesMemory(malformed, "local:fixture", 10); fail("Ambiguous flags must be rejected"); }
            catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void unknownConfigurationUserShapeCannotBeMistakenForNoOverride() throws Exception {
        BrightnessProvenance originalDefault = originalDefault();
        for (String entry : new String[]{"      User not-a-number:\n", "      UserId=10\n",
                "      BrightnessConfiguration{fixture}\n", "      set by: fixture-owner\n"}) {
            try {
                assertFalse("Unrecognized configuration entry must not prove DEFAULT: " + entry,
                        originalDefault.matchesMemory(legacy("LegacyPersistentDataStore:", entry, "") + END, "local:fixture", 10));
            } catch (IllegalArgumentException unsupported) { /* Explicit unsupported is also fail-closed. */ }
        }
    }

    @Test public void otherUsersRemainSeparateAndMalformedGlobalOwnershipFailsClosed() throws Exception {
        BrightnessProvenance originalDefault = originalDefault();
        String other = "      User 11:\n        BrightnessConfiguration{other-user}\n";
        assertTrue(originalDefault.matchesMemory(legacy("LegacyPersistentDataStore:", other, "") + END, "local:fixture", 10));
        assertTrue(originalDefault.matchesMemory(legacy("LegacyPersistentDataStore:", "", other) + END, "local:fixture", 10));
        for (String[] sections : new String[][]{{other + other, ""}, {"", "    UserId=10\n"}}) {
            try {
                assertFalse("Ambiguous ownership must not prove DEFAULT",
                        originalDefault.matchesMemory(legacy("LegacyPersistentDataStore:", sections[0], sections[1]) + END, "local:fixture", 10));
            } catch (IllegalArgumentException unsupported) { /* Explicit unsupported is also fail-closed. */ }
        }
    }

    private static BrightnessProvenance originalDefault() throws Exception {
        Constructor<BrightnessProvenance> constructor = BrightnessProvenance.class.getDeclaredConstructor(
                String.class, JSONObject.class, String.class, JSONObject.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance("DEFAULT", null, null, null, null);
    }

    private static String legacy(String header, String perDisplayConfiguration, String globalConfiguration) {
        return header + "\n  mLoaded=true\n  mDirty=false\n  DisplayStates:\n    0: local:fixture\n"
                + "      ColorMode=0\n      BrightnessValues:\nUser: 10 Value: 0.18\n"
                + "      DisplayBrightnessConfigurations:\n" + perDisplayConfiguration
                + "      ConnectionPreference=0\n      Resolution=1080 2400\n      RefreshRate=60.0\n      HdrPreference=0\n"
                + "  StableDeviceValues:\n    StableDisplayWidth=1080\n    StableDisplayHeight=2400\n"
                + "  GlobalBrightnessConfigurations:\n" + globalConfiguration
                + "  mBrightnessNitsForDefaultDisplay=600.0\n";
    }

    private static void reject(String dump) {
        try { BrightnessProvenance.legacyMemoryBlock(dump); fail("Ambiguous or unbounded persistence block must fail"); }
        catch (IllegalArgumentException expected) { }
        try { BrightnessProvenance.hasActiveV2(dump); fail("V2 detection must not bypass persistence block validation"); }
        catch (IllegalArgumentException expected) { }
    }
}
