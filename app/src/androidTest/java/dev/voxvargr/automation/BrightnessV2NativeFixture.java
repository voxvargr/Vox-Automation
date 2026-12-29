package dev.voxvargr.automation;

import android.os.Process;
import android.util.Xml;
import org.json.JSONObject;
import org.xmlpull.v1.XmlSerializer;
import java.io.ByteArrayOutputStream;

/** Synthetic Android framework/v2-store fixtures only; no display service setter. */
public final class BrightnessV2NativeFixture {
    private static int checks;
    private static final String DISPLAY = "local:v2-fixture";
    private static final String PACKAGE = "dev.vox.synthetic.v2";
    private static Object config, other;
    private static JSONObject captured, otherCaptured;

    private BrightnessV2NativeFixture() { }

    public static void main(String[] args) throws Exception {
        require(Process.myUid() == 0, "Root fixture required");
        config = configuration("Synthetic v2 target", 1);
        other = configuration("Synthetic v2 other", 2);
        captured = BrightnessConfigurationCodec.capture(config);
        otherCaptured = BrightnessConfigurationCodec.capture(other);
        for (boolean binary : new boolean[]{false, true}) {
            for (String kind : new String[]{"DEFAULT", "PER_DISPLAY_OVERRIDE", "GLOBAL_FALLBACK"}) {
                BrightnessProvenanceV2.Result result = parse(kind, binary, "valid");
                require(kind.equals(result.kind), label(binary, kind));
                require(kind.equals("DEFAULT") || PACKAGE.equals(result.packageName), "Selected package attribution");
                require(kind.equals("DEFAULT") || BrightnessConfigurationCodec.fingerprint(captured).equals(
                        BrightnessConfigurationCodec.fingerprint(result.configuration)), "Selected complete native configuration");
                require(BrightnessProvenanceV2.memoryMatches(memory(kind, "valid"), DISPLAY, 10, result), "Matching v2 in-memory configuration");
                require(!BrightnessProvenanceV2.memoryMatches(memory(kind, "dirty"), DISPLAY, 10, result), "Dirty in-memory store is not settled");
                require(!BrightnessProvenanceV2.memoryMatches(memory(kind, "not-loaded"), DISPLAY, 10, result), "Unloaded v2 store is not absence proof");
                require(!BrightnessProvenanceV2.memoryMatches("LegacyPersistentDataStore:\n  mLoaded=true\n  mDirty=false\n", DISPLAY, 10, result), "Legacy-only block is not v2 evidence");
                require(!BrightnessProvenanceV2.memoryMatches(memory(kind, "duplicate-user"), DISPLAY, 10, result), "Duplicate memory user identity rejected");
                require(!BrightnessProvenanceV2.memoryMatches(memory(kind, "duplicate-display"), DISPLAY, 10, result), "Duplicate memory display identity rejected");
            }
            BrightnessProvenanceV2.Result withGlobal = parse("PER_DISPLAY_OVERRIDE", binary, "with-global");
            require("PER_DISPLAY_OVERRIDE".equals(withGlobal.kind), "Per-display override takes precedence");
            require(withGlobal.globalConfiguration != null, "Underlying global context retained");
            require(BrightnessConfigurationCodec.fingerprint(otherCaptured).equals(
                    BrightnessConfigurationCodec.fingerprint(withGlobal.globalConfiguration)), "Global context remains distinct");
            require("dev.vox.synthetic.v2-global".equals(withGlobal.globalPackage), "Global context attribution retained");
            require(BrightnessProvenanceV2.memoryMatches(memory("PER_DISPLAY_OVERRIDE", "with-global"), DISPLAY, 10, withGlobal), "Both v2 memory ownership contexts match");
            require(!BrightnessProvenanceV2.memoryMatches(memory("PER_DISPLAY_OVERRIDE", "valid"), DISPLAY, 10, withGlobal), "Missing newer global context cannot match");
            require(!BrightnessProvenanceV2.memoryMatches(memory("PER_DISPLAY_OVERRIDE", "wrong-configuration"), DISPLAY, 10,
                    parse("PER_DISPLAY_OVERRIDE", binary, "valid")), "Different native curve cannot match memory");
            require(!BrightnessProvenanceV2.memoryMatches(memory("PER_DISPLAY_OVERRIDE", "wrong-package"), DISPLAY, 10,
                    parse("PER_DISPLAY_OVERRIDE", binary, "valid")), "Changed package attribution cannot match memory");
            require(!BrightnessProvenanceV2.memoryMatches(memory("PER_DISPLAY_OVERRIDE", "null-configuration"), DISPLAY, 10,
                    parse("PER_DISPLAY_OVERRIDE", binary, "valid")), "Null native configuration is not an explicit override");
            require("PER_DISPLAY_OVERRIDE".equals(parse("PER_DISPLAY_OVERRIDE", binary, "leading-zero-user").kind), "Numeric user serial selection");
            require("PER_DISPLAY_OVERRIDE".equals(parse("PER_DISPLAY_OVERRIDE", binary, "no-root-version").kind), "Native v2 writer does not require an explicit version attribute");
            require("PER_DISPLAY_OVERRIDE".equals(parse("PER_DISPLAY_OVERRIDE", binary, "typed-user-serial").kind), "Typed integer user serial selection");
            byte[] bytes = store("PER_DISPLAY_OVERRIDE", binary, "valid");
            BrightnessProvenanceV2.Result otherUser = BrightnessProvenanceV2.parse(bytes, DISPLAY, 11, otherCaptured);
            require("PER_DISPLAY_OVERRIDE".equals(otherUser.kind) && "dev.vox.synthetic.v2-other".equals(otherUser.packageName), "Other user remains separately selected");
            BrightnessProvenanceV2.Result otherDisplay = BrightnessProvenanceV2.parse(bytes, "local:v2-before", 10, otherCaptured);
            require("PER_DISPLAY_OVERRIDE".equals(otherDisplay.kind) && "dev.vox.synthetic.v2-other".equals(otherDisplay.packageName), "Other display remains separately selected");
            for (String variant : new String[]{"bad-root-version", "duplicate-user", "missing-user", "bad-user", "duplicate-display", "missing-display", "empty-display", "duplicate-user-container", "duplicate-display-container", "duplicate-global", "duplicate-per", "unknown-root", "unknown-user", "unknown-display", "bad-hdr", "nested-scalar", "null-configuration"}) {
                reject(store("PER_DISPLAY_OVERRIDE", binary, variant), captured, label(binary, variant));
            }
            reject(bytes, otherCaptured, label(binary, "effective-mismatch"));
        }
        System.out.println("PASS: " + checks + " real-framework v2 XML/ABX/ownership-memory checks; no native display writes.");
    }

    private static Object configuration(String description, int multiplier) throws Exception {
        Class<?> type = Class.forName("android.hardware.display.BrightnessConfiguration$Builder");
        Object builder = type.getConstructor(float[].class, float[].class)
                .newInstance(new float[]{0, 10, 100}, new float[]{multiplier, 10 * multiplier, 100 * multiplier});
        type.getMethod("setDescription", String.class).invoke(builder, description);
        return type.getMethod("build").invoke(builder);
    }

    private static BrightnessProvenanceV2.Result parse(String kind, boolean binary, String variant) throws Exception {
        return BrightnessProvenanceV2.parse(store(kind, binary, variant), DISPLAY, 10, captured);
    }

    private static byte[] store(String kind, boolean binary, String variant) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Class<?> typed = Class.forName("com.android.modules.utils.TypedXmlSerializer");
        Object writer = binary ? Xml.class.getMethod("newBinarySerializer").invoke(null)
                : Class.forName("com.android.internal.util.XmlUtils").getMethod("makeTyped", XmlSerializer.class).invoke(null, Xml.newSerializer());
        XmlSerializer xml = (XmlSerializer) writer;
        xml.setOutput(bytes, "UTF-8"); xml.startDocument(null, true);
        xml.startTag(null, "display-manager-state");
        if (!variant.equals("no-root-version")) xml.attribute(null, "version", variant.equals("bad-root-version") ? "99" : "2");
        xml.startTag(null, "remembered-wifi-displays").endTag(null, "remembered-wifi-displays");
        xml.startTag(null, "stable-device-values"); scalar(xml, "stable-display-width", "1080"); scalar(xml, "stable-display-height", "2400"); xml.endTag(null, "stable-device-values");
        scalar(xml, "brightness-nits-for-default-display", "600");
        xml.startTag(null, "user-states");
        userStart(xml, "11"); xml.startTag(null, "display-states"); display(xml, writer, typed, DISPLAY, other, "dev.vox.synthetic.v2-other", "valid"); xml.endTag(null, "display-states"); xml.endTag(null, "user");
        xml.startTag(null, "user");
        if (variant.equals("typed-user-serial")) typed.getMethod("attributeInt", String.class, String.class, int.class).invoke(writer, null, "user-serial", 10);
        else if (!variant.equals("missing-user")) xml.attribute(null, "user-serial", variant.equals("bad-user") ? "invalid-user" : variant.equals("leading-zero-user") ? "00010" : "10");
        if (kind.equals("GLOBAL_FALLBACK")) nativeConfiguration(xml, writer, typed, config, PACKAGE, false);
        if (variant.equals("with-global")) nativeConfiguration(xml, writer, typed, other, "dev.vox.synthetic.v2-global", false);
        if (variant.equals("duplicate-global")) { nativeConfiguration(xml, writer, typed, config, PACKAGE, false); nativeConfiguration(xml, writer, typed, config, PACKAGE, false); }
        xml.startTag(null, "display-states");
        display(xml, writer, typed, "local:v2-before", other, "dev.vox.synthetic.v2-other", "valid");
        display(xml, writer, typed, DISPLAY, kind.equals("PER_DISPLAY_OVERRIDE") ? config : null, PACKAGE, variant);
        if (variant.equals("duplicate-display")) display(xml, writer, typed, DISPLAY, null, PACKAGE, "valid");
        display(xml, writer, typed, "local:v2-after", other, "dev.vox.synthetic.v2-other", "valid");
        xml.endTag(null, "display-states");
        if (variant.equals("duplicate-display-container")) xml.startTag(null, "display-states").endTag(null, "display-states");
        if (variant.equals("unknown-user")) scalar(xml, "brightness-configuration-vendor", "SYNTHETIC_PRIVATE_TEXT");
        xml.endTag(null, "user");
        if (variant.equals("duplicate-user")) { userStart(xml, "10"); xml.endTag(null, "user"); }
        xml.endTag(null, "user-states");
        if (variant.equals("duplicate-user-container")) xml.startTag(null, "user-states").endTag(null, "user-states");
        if (variant.equals("unknown-root")) scalar(xml, "vendor-brightness", "SYNTHETIC_PRIVATE_TEXT");
        xml.endTag(null, "display-manager-state"); xml.endDocument(); xml.flush();
        return bytes.toByteArray();
    }

    private static void userStart(XmlSerializer xml, String serial) throws Exception { xml.startTag(null, "user").attribute(null, "user-serial", serial); }

    private static void display(XmlSerializer xml, Object writer, Class<?> typed, String id, Object c, String pkg, String variant) throws Exception {
        xml.startTag(null, "display");
        if (!variant.equals("missing-display")) xml.attribute(null, "unique-id", variant.equals("empty-display") ? "" : id);
        scalar(xml, "color-mode", "0"); scalar(xml, "brightness", "0.18");
        if (c != null) nativeConfiguration(xml, writer, typed, c, pkg, variant.equals("null-configuration"));
        if (variant.equals("duplicate-per")) nativeConfiguration(xml, writer, typed, c, pkg, false);
        xml.startTag(null, "display-mode"); scalar(xml, "resolution-width", "1080"); scalar(xml, "resolution-height", "2400"); scalar(xml, "refresh-rate", "60.0"); xml.endTag(null, "display-mode");
        scalar(xml, "connection-preference", "0");
        if (variant.equals("nested-scalar")) { xml.startTag(null, "hdr-preference"); nativeConfiguration(xml, writer, typed, config, PACKAGE, false); xml.endTag(null, "hdr-preference"); }
        else scalar(xml, "hdr-preference", variant.equals("bad-hdr") ? "SYNTHETIC_PRIVATE_TEXT" : "0");
        if (variant.equals("unknown-display")) scalar(xml, "vendor-brightness", "SYNTHETIC_PRIVATE_TEXT");
        xml.endTag(null, "display");
    }

    private static void nativeConfiguration(XmlSerializer xml, Object writer, Class<?> typed, Object c, String pkg, boolean empty) throws Exception {
        xml.startTag(null, "brightness-configuration").attribute(null, "package-name", pkg).attribute(null, "timestamp", "1767225600000");
        if (!empty) c.getClass().getMethod("saveToXml", typed).invoke(c, writer);
        xml.endTag(null, "brightness-configuration");
    }

    private static String memory(String kind, String variant) {
        StringBuilder s = new StringBuilder("PersistentDataStore:\n--------------------\n  mLoaded=");
        s.append(variant.equals("not-loaded") ? "false" : "true").append("\n  mDirty=").append(variant.equals("dirty") ? "true" : "false").append('\n');
        s.append("  brightness-nits-for-default-display=600.0\n  StableDeviceValues{mWidth=1080, mHeight=2400}\n");
        s.append("  UserState serial=11:\n    DisplayState uniqueId=").append(DISPLAY).append(":\n      ").append(wrapper(other, "dev.vox.synthetic.v2-other")).append('\n');
        s.append("  UserState serial=10:\n");
        if (kind.equals("GLOBAL_FALLBACK")) s.append("    ").append(wrapper(config, PACKAGE)).append('\n');
        if (variant.equals("with-global")) s.append("    ").append(wrapper(other, "dev.vox.synthetic.v2-global")).append('\n');
        s.append("    DisplayState uniqueId=local:v2-before:\n      ").append(wrapper(other, "dev.vox.synthetic.v2-other")).append('\n');
        s.append("    DisplayState uniqueId=").append(DISPLAY).append(":\n      hdr-preference=0\n      brightness=0.18\n");
        if (kind.equals("PER_DISPLAY_OVERRIDE")) s.append("      ").append(wrapper(variant.equals("wrong-configuration") ? other : variant.equals("null-configuration") ? null : config, variant.equals("wrong-package") ? "dev.vox.synthetic.changed" : PACKAGE)).append('\n');
        s.append("      DisplayMode{mWidth=1080, mHeight=2400, mRefreshRate=60.0}\n      color-mode=0\n      connection-preference=0\n");
        if (variant.equals("duplicate-display")) s.append("    DisplayState uniqueId=").append(DISPLAY).append(":\n      color-mode=0\n");
        s.append("    DisplayState uniqueId=local:v2-after:\n      ").append(wrapper(other, "dev.vox.synthetic.v2-other")).append('\n');
        if (variant.equals("duplicate-user")) s.append("  UserState serial=10:\n");
        s.append("LegacyPersistentDataStore:\n--------------------\n  mLoaded=true\n  mDirty=false\n  DisplayStates:\n  StableDeviceValues:\n  GlobalBrightnessConfigurations:\n  mBrightnessNitsForDefaultDisplay=600.0\nDisplay Window Policy Controllers:\n");
        return s.toString();
    }

    private static String wrapper(Object c, String pkg) {
        return "BrightnessConfiguration{mConfiguration=" + c + ", mTimestamp=2026-01-01 00:00:00.000, mPackageName='" + pkg + "'}";
    }

    private static void scalar(XmlSerializer xml, String tag, String value) throws Exception { xml.startTag(null, tag).text(value).endTag(null, tag); }

    private static void reject(byte[] bytes, JSONObject effective, String label) throws Exception {
        boolean rejected = false;
        try { BrightnessProvenanceV2.parse(bytes, DISPLAY, 10, effective); }
        catch (Exception expected) { rejected = true; require(!String.valueOf(expected.getMessage()).contains("SYNTHETIC_PRIVATE_TEXT"), "Rejected v2 structure does not leak private scalar contents"); }
        require(rejected, "Invalid or unsupported v2 state rejected: " + label);
    }

    private static String label(boolean binary, String label) { return (binary ? "ABX " : "XML ") + label; }
    private static void require(boolean condition, String label) { if (!condition) throw new AssertionError(label); checks++; }
}
