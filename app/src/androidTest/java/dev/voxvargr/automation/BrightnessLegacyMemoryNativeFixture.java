package dev.voxvargr.automation;

import android.os.Process;
import org.json.JSONObject;

/** Exact reviewed AOSP legacy dump emitter with real native configs; no display setter. */
public final class BrightnessLegacyMemoryNativeFixture {
    private static int checks;
    private BrightnessLegacyMemoryNativeFixture() { }

    public static void main(String[] args) throws Exception {
        require(Process.myUid() == 0, "Root fixture required");
        Object configuration = nativeConfiguration("modelId:12", 1);
        Object other = nativeConfiguration("modelId:13", 2);
        JSONObject captured = BrightnessConfigurationCodec.capture(configuration);
        JSONObject otherCaptured = BrightnessConfigurationCodec.capture(other);
        for (String header : new String[]{"PersistentDataStore:", "LegacyPersistentDataStore:"}) {
            for (boolean targetFirst : new boolean[]{false, true}) {
                String dump = store(header, targetFirst, configuration, other, "com.google.android.apps.turbo", 0);
                BrightnessProvenance expected = new BrightnessProvenance("PER_DISPLAY_OVERRIDE", captured,
                        "com.google.android.apps.turbo", null, null);
                require(expected.matchesMemory(dump, "local:4619827677550801153", 0), "Explicit source-format outer state matches");
                require(expected.matchesMemory(dump, "local:4619827677550801152", 0), "Identical inner state remains separately selectable");
                require(!expected.matchesMemory(dump, "local:missing", 0), "Missing display cannot prove explicit ownership");
                require(!expected.matchesMemory(dump, "local:4619827677550801153", 11), "Different user cannot prove explicit ownership");
                require(!expected.matchesMemory(store(header, targetFirst, configuration, other, "changed.owner", 0),
                        "local:4619827677550801153", 0), "Changed attribution is rejected");
                require(!expected.matchesMemory(store(header, targetFirst, other, configuration, "com.google.android.apps.turbo", 0),
                        "local:4619827677550801153", 0), "Changed native curve is rejected");
                BrightnessProvenance global = new BrightnessProvenance("GLOBAL_FALLBACK", captured,
                        "com.google.android.apps.turbo", captured, "com.google.android.apps.turbo");
                String globalDump = store(header, targetFirst, null, other, "com.google.android.apps.turbo", 0)
                        .replace("  GlobalBrightnessConfigurations:\n", "  GlobalBrightnessConfigurations:\n"
                                + user(configuration, 0, "com.google.android.apps.turbo", "      "));
                require(global.matchesMemory(globalDump, "local:4619827677550801153", 0), "Global source-format state matches");
                BrightnessProvenance explicitWithGlobal = new BrightnessProvenance("PER_DISPLAY_OVERRIDE", captured,
                        "com.google.android.apps.turbo", otherCaptured, "fixture.global");
                require(explicitWithGlobal.matchesMemory(dump.replace("  GlobalBrightnessConfigurations:\n",
                        "  GlobalBrightnessConfigurations:\n" + user(other, 0, "fixture.global", "      ")),
                        "local:4619827677550801153", 0), "Distinct underlying global state matches");
                JSONObject diagnostic = diagnose(dump, "local:4619827677550801153", 0, captured);
                require("EXPECTED_EVIDENCE_PRESENT".equals(diagnostic.getString("code")), "Complete native diagnostic evidence matches");
                String dirty = dump.replace("mDirty=false", "mDirty=true");
                JSONObject dirtyDiagnostic = diagnose(dirty, "local:4619827677550801153", 0, captured);
                require(dirtyDiagnostic.getBoolean("dirty") && "EXPECTED_EVIDENCE_PRESENT".equals(dirtyDiagnostic.getString("code")),
                        "Dirty is informational when actual records agree");
                require(expected.matchesMemory(dirty, "local:4619827677550801153", 0), "Unrelated pending store state does not reject matching ownership");
                require(!expected.matchesMemory(store(header, targetFirst, configuration, other, "changed.owner", 0)
                        .replace("mDirty=false", "mDirty=true"), "local:4619827677550801153", 0), "Dirty never excuses a changed owner");
                require(!expected.matchesMemory(store(header, targetFirst, other, configuration, "com.google.android.apps.turbo", 0)
                        .replace("mDirty=false", "mDirty=true"), "local:4619827677550801153", 0), "Dirty never excuses a changed curve");
                require("DISPLAY_MISSING".equals(diagnose(dump, "local:missing", 0, captured).getString("code")), "Missing display is distinguished");
                require("USER_MISSING".equals(diagnose(dump, "local:4619827677550801153", 12, captured).getString("code")), "Missing user is distinguished");
                require("OWNER_DIFFERS".equals(diagnose(store(header, targetFirst, configuration, other, "changed.owner", 0),
                        "local:4619827677550801153", 0, captured).getString("code")), "Changed owner is distinguished");
                require("CONFIGURATION_TEXT_DIFFERS".equals(diagnose(store(header, targetFirst, other, configuration,
                        "com.google.android.apps.turbo", 0), "local:4619827677550801153", 0, captured).getString("code")),
                        "Changed configuration is distinguished");
                String text = diagnostic.toString();
                require(!text.contains("modelId:") && !text.contains("com.google.android.apps.turbo")
                        && !text.contains("local:461982"), "Diagnostic excludes raw configuration, owner, and display ID");
            }
        }
        System.out.println("PASS: " + checks + " exact-source legacy memory checks with real framework configurations; no display writes.");
    }

    private static JSONObject diagnose(String dump, String display, long user, JSONObject expected) {
        return BrightnessMemoryDiagnostics.describe(dump, display, user, expected,
                "com.google.android.apps.turbo", "PER_DISPLAY_OVERRIDE", null, null);
    }

    private static Object nativeConfiguration(String description, int multiplier) throws Exception {
        Class<?> type = Class.forName("android.hardware.display.BrightnessConfiguration$Builder");
        Object builder = type.getConstructor(float[].class, float[].class)
                .newInstance(new float[]{0, 0.006737947f, 1, 100}, new float[]{4.961469f, 4.961469f, 10 * multiplier, 100 * multiplier});
        type.getMethod("setDescription", String.class).invoke(builder, description);
        return type.getMethod("build").invoke(builder);
    }

    private static String store(String header, boolean targetFirst, Object config, Object other, String pkg, int serial) {
        String outer = display(0, "local:4619827677550801153", config, other, pkg, serial);
        String inner = display(1, "local:4619827677550801152", config, other, pkg, serial);
        return header + "\n--------------------\n  mLoaded=true\n  mDirty=false\n  RememberedWifiDisplays:\n"
                + "  DisplayStates:\n" + (targetFirst ? outer + inner : inner + outer)
                + "  StableDeviceValues:\n      StableDisplayWidth=1080\n      StableDisplayHeight=2400\n"
                + "  GlobalBrightnessConfigurations:\n  mBrightnessNitsForDefaultDisplay=-1.0\n"
                + "Display Window Policy Controllers: size=0\n";
    }

    private static String display(int index, String id, Object config, Object other, String pkg, int serial) {
        return "    " + index + ": " + id + "\n      ColorMode=0\n      BrightnessValues:\n"
                + "User: 0 Value: 0.18\n      DisplayBrightnessConfigurations:\n"
                + (config == null ? "" : user(config, serial, pkg, "      "))
                + user(other, 11, "fixture.other-user", "      ")
                + "      ConnectionPreference=0\n      HdrPreference=0\n      Resolution=1080 2400\n      RefreshRate=60.0\n";
    }

    private static String user(Object config, int serial, String pkg, String prefix) {
        return prefix + "User " + serial + ":\n" + prefix + "  set at: 2026-10-28 08:12:00.000\n"
                + prefix + "  set by: " + pkg + "\n" + prefix + "  " + config + "\n";
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }
}
