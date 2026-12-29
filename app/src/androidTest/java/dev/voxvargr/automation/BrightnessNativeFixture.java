package dev.voxvargr.automation;

import android.os.Process;
import android.util.Xml;
import org.json.JSONObject;
import org.xmlpull.v1.XmlSerializer;
import java.io.ByteArrayOutputStream;

/**
 * Root app_process test entry in the TEST APK only. Constructs synthetic framework
 * configurations and parses private in-memory fixtures; never calls a display setter.
 */
public final class BrightnessNativeFixture {
    private static int checks;
    private BrightnessNativeFixture() { }

    public static void main(String[] args) throws Exception {
        require(Process.myUid() == 0, "Root fixture required");
        Class<?> type = Class.forName("android.hardware.display.BrightnessConfiguration");
        Class<?> builderType = Class.forName(type.getName() + "$Builder");
        Object builder = builderType.getConstructor(float[].class, float[].class)
                .newInstance(new float[]{0, 5, 100}, new float[]{1, 15, 100});
        builderType.getMethod("setDescription", String.class).invoke(builder, "Synthetic metadata fixture");
        builderType.getMethod("setShouldCollectColorSamples", boolean.class).invoke(builder, true);
        builderType.getMethod("setShortTermModelTimeoutMillis", long.class).invoke(builder, 90000L);
        builderType.getMethod("setShortTermModelLowerLuxMultiplier", float.class).invoke(builder, 0.6f);
        builderType.getMethod("setShortTermModelUpperLuxMultiplier", float.class).invoke(builder, 1.5f);
        Class<?> correction = Class.forName("android.hardware.display.BrightnessCorrection");
        Object c = correction.getMethod("createScaleAndTranslateLog", float.class, float.class)
                .invoke(null, 1.1f, 0.2f);
        builderType.getMethod("addCorrectionByPackageName", String.class, correction)
                .invoke(builder, "dev.vox.synthetic.fixture", c);
        builderType.getMethod("addCorrectionByCategory", int.class, correction).invoke(builder, 3, c);
        Object configuration = builderType.getMethod("build").invoke(builder);
        JSONObject captured = BrightnessConfigurationCodec.capture(configuration);
        require(configuration.equals(BrightnessConfigurationCodec.rebuild(captured)), "Full metadata round trip");
        require(captured.getJSONObject("packageCorrections").length() == 1, "Package corrections retained");
        require(captured.getJSONObject("categoryCorrections").length() == 1, "Category corrections retained");
        require(captured.getBoolean("collectColor"), "Color sample flag retained");
        require(captured.getLong("modelTimeout") == 90000L, "Learning timeout retained");
        require(captured.getString("upperLuxMultiplier").equals("1.5"), "Upper multiplier retained");
        require(captured.getString("lowerLuxMultiplier").equals("0.6"), "Lower multiplier retained");
        Object upperOnly = builderType.getConstructor(float[].class, float[].class)
                .newInstance(new float[]{0, 100}, new float[]{1, 100});
        builderType.getMethod("setShortTermModelUpperLuxMultiplier", float.class).invoke(upperOnly, 1.7f);
        Object upperConfiguration = builderType.getMethod("build").invoke(upperOnly);
        JSONObject upperCaptured = BrightnessConfigurationCodec.capture(upperConfiguration);
        require(upperConfiguration.equals(BrightnessConfigurationCodec.rebuild(upperCaptured)), "Upper-only metadata round trip");
        require(upperCaptured.getString("lowerLuxMultiplier").equals("NaN"), "Default NaN metadata preserved");

        Object otherBuilder = builderType.getConstructor(float[].class, float[].class)
                .newInstance(new float[]{0, 5, 100}, new float[]{2, 30, 200});
        builderType.getMethod("setDescription", String.class).invoke(otherBuilder, "Other user or panel fixture");
        Object otherConfiguration = builderType.getMethod("build").invoke(otherBuilder);
        JSONObject otherCaptured = BrightnessConfigurationCodec.capture(otherConfiguration);

        for (boolean binary : new boolean[]{false, true}) {
            for (String kind : new String[]{"DEFAULT", "PER_DISPLAY_OVERRIDE", "GLOBAL_FALLBACK"}) {
                byte[] bytes = storeFixture(configuration, otherConfiguration, kind, binary, "valid");
                BrightnessProvenance provenance = BrightnessProvenance.parse(bytes, "local:fixture", 10, captured);
                require(kind.equals(provenance.kind), (binary ? "ABX " : "XML ") + kind + " provenance");
                require(!kind.equals("GLOBAL_FALLBACK") || provenance.hasGlobal, "Global override recognized");
                require(kind.equals("DEFAULT") || "dev.vox.synthetic.fixture".equals(provenance.packageName), "Stored attribution retained");
                require(kind.equals("DEFAULT") || BrightnessConfigurationCodec.fingerprint(captured).equals(
                        BrightnessConfigurationCodec.fingerprint(provenance.configuration)), "Correct target configuration selected");
                BrightnessProvenance otherUser = BrightnessProvenance.parse(bytes, "local:fixture", 11, otherCaptured);
                require("PER_DISPLAY_OVERRIDE".equals(otherUser.kind), "Another user's distinct override selected by serial");
                require("dev.vox.synthetic.other-user".equals(otherUser.packageName), "Other-user attribution remains separate");
                for (String panel : new String[]{"local:before", "local:after"}) {
                    BrightnessProvenance otherPanel = BrightnessProvenance.parse(bytes, panel, 10, otherCaptured);
                    require("PER_DISPLAY_OVERRIDE".equals(otherPanel.kind), "Other physical display selected by unique ID");
                    require("dev.vox.synthetic.other-panel".equals(otherPanel.packageName), "Other-panel attribution remains separate");
                }
            }
            BrightnessProvenance withGlobal = BrightnessProvenance.parse(storeFixture(configuration,
                    otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "with-global"), "local:fixture", 10, captured);
            require("PER_DISPLAY_OVERRIDE".equals(withGlobal.kind), "Explicit per-display override takes precedence over global");
            require(withGlobal.hasGlobal, "Underlying global context retained");
            require(BrightnessConfigurationCodec.fingerprint(otherCaptured).equals(
                    BrightnessConfigurationCodec.fingerprint(withGlobal.globalConfiguration)), "Separate global context captured");
            require("dev.vox.synthetic.global-context".equals(withGlobal.globalPackage), "Global attribution captured");
            BrightnessProvenance leadingZeroSerial = BrightnessProvenance.parse(storeFixture(configuration,
                    otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "leading-zero-user-serial"), "local:fixture", 10, captured);
            require("PER_DISPLAY_OVERRIDE".equals(leadingZeroSerial.kind), "User serial is selected numerically");
            BrightnessProvenance originalHdr = BrightnessProvenance.parse(storeFixture(configuration,
                    otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "valid"), "local:fixture", 10, captured);
            BrightnessProvenance changedHdr = BrightnessProvenance.parse(storeFixture(configuration,
                    otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "changed-hdr-preference"), "local:fixture", 10, captured);
            require(originalHdr.token.equals(changedHdr.token), "Independent HDR preference does not change curve ownership");
            require(BrightnessConfigurationCodec.fingerprint(originalHdr.configuration).equals(
                    BrightnessConfigurationCodec.fingerprint(changedHdr.configuration)), "Independent HDR preference does not alter the curve snapshot");
            BrightnessProvenance withoutHdr = BrightnessProvenance.parse(storeFixture(configuration,
                    otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "no-hdr-preference"), "local:fixture", 10, captured);
            require(originalHdr.token.equals(withoutHdr.token), "Older stores without HDR preference retain the same ownership");
            reject(storeFixture(configuration, otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, "valid"),
                    otherCaptured, (binary ? "ABX " : "XML ") + "stored-effective-mismatch");

            for (String malformed : new String[]{"duplicate-display", "missing-display-id", "empty-display-id",
                    "duplicate-per-container", "duplicate-global-container", "duplicate-user-configuration",
                    "malformed-user-serial", "unknown-display-brightness", "unknown-configuration-child",
                    "nested-scalar-brightness", "invalid-connection-preference", "two-unknown-display-tags", "invalid-hdr-preference",
                    "overflow-hdr-preference", "empty-hdr-preference", "nested-hdr-brightness"}) {
                reject(storeFixture(configuration, otherConfiguration, "PER_DISPLAY_OVERRIDE", binary, malformed),
                        captured, (binary ? "ABX " : "XML ") + malformed);
            }
        }
        System.out.println("PASS: " + checks + " real-framework metadata/XML/ABX fixture checks; no native display writes.");
    }

    private static byte[] storeFixture(Object config, Object otherConfig, String kind, boolean binary, String variant) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Class<?> typed = Class.forName("com.android.modules.utils.TypedXmlSerializer");
        Object writer;
        if (binary) {
            writer = Xml.class.getMethod("newBinarySerializer").invoke(null);
        } else {
            writer = Class.forName("com.android.internal.util.XmlUtils")
                    .getMethod("makeTyped", XmlSerializer.class).invoke(null, Xml.newSerializer());
        }
        XmlSerializer xml = (XmlSerializer) writer;
        xml.setOutput(bytes, "UTF-8");
        xml.startDocument(null, true);
        xml.startTag(null, "display-manager-state");
        xml.startTag(null, "remembered-wifi-displays");
        xml.endTag(null, "remembered-wifi-displays");
        xml.startTag(null, "display-states");
        otherDisplay(xml, writer, typed, otherConfig, "local:before");
        xml.startTag(null, "display");
        if (!variant.equals("missing-display-id"))
            xml.attribute(null, "unique-id", variant.equals("empty-display-id") ? "" : "local:fixture");
        scalar(xml, "color-mode", "0");
        xml.startTag(null, "brightness-value").attribute(null, "user-serial", "10").text("0.18").endTag(null, "brightness-value");
        xml.startTag(null, "brightness-value").attribute(null, "user-serial", "11").text("0.47").endTag(null, "brightness-value");
        xml.startTag(null, "brightness-configurations");
        configuration(xml, writer, typed, otherConfig, "11", "dev.vox.synthetic.other-user");
        if (kind.equals("PER_DISPLAY_OVERRIDE")) configuration(xml, writer, typed, config,
                variant.equals("malformed-user-serial") ? "not-a-user"
                        : variant.equals("leading-zero-user-serial") ? "00010" : "10", "dev.vox.synthetic.fixture");
        if (variant.equals("duplicate-user-configuration"))
            configuration(xml, writer, typed, config, "10", "dev.vox.synthetic.fixture");
        if (variant.equals("unknown-configuration-child")) scalar(xml, "brightness-configuration-v2", "unknown");
        xml.endTag(null, "brightness-configurations");
        if (variant.equals("duplicate-per-container")) {
            xml.startTag(null, "brightness-configurations").endTag(null, "brightness-configurations");
        }
        // QPR2's real writer emits this scalar after the per-display configuration.
        // Its presence must neither hide that configuration nor become an override itself.
        if (variant.equals("nested-scalar-brightness")) {
            xml.startTag(null, "connection-preference");
            xml.startTag(null, "brightness-configurations");
            configuration(xml, writer, typed, config, "10", "dev.vox.synthetic.fixture");
            xml.endTag(null, "brightness-configurations");
            xml.endTag(null, "connection-preference");
        } else scalar(xml, "connection-preference", variant.equals("invalid-connection-preference") ? "invalid-scalar-content" : "0");
        // Android 17's legacy writer emits this independent integer after connection preference.
        if (variant.equals("nested-hdr-brightness")) {
            xml.startTag(null, "hdr-preference");
            xml.startTag(null, "brightness-configurations");
            configuration(xml, writer, typed, config, "10", "dev.vox.synthetic.fixture");
            xml.endTag(null, "brightness-configurations");
            xml.endTag(null, "hdr-preference");
        } else if (!variant.equals("no-hdr-preference")) {
            scalar(xml, "hdr-preference", variant.equals("invalid-hdr-preference") ? "invalid-hdr-content"
                    : variant.equals("overflow-hdr-preference") ? "2147483648"
                    : variant.equals("empty-hdr-preference") ? ""
                    : variant.equals("changed-hdr-preference") ? "1" : "0");
        }
        scalar(xml, "resolution-width", "1080");
        scalar(xml, "resolution-height", "2400");
        scalar(xml, "refresh-rate", "60.0");
        if (variant.equals("unknown-display-brightness")) scalar(xml, "vendor-brightness-configuration", "unknown");
        if (variant.equals("two-unknown-display-tags")) {
            scalar(xml, "vendor-display-preference", "SYNTHETIC_PRIVATE_VALUE");
            scalar(xml, "vendor-brightness-configuration", "SYNTHETIC_PRIVATE_VALUE");
        }
        xml.endTag(null, "display");
        if (variant.equals("duplicate-display")) {
            xml.startTag(null, "display").attribute(null, "unique-id", "local:fixture");
            xml.startTag(null, "brightness-configurations").endTag(null, "brightness-configurations");
            xml.endTag(null, "display");
        }
        otherDisplay(xml, writer, typed, otherConfig, "local:after");
        xml.endTag(null, "display-states");
        xml.startTag(null, "stable-device-values");
        scalar(xml, "stable-display-width", "1080");
        scalar(xml, "stable-display-height", "2400");
        xml.endTag(null, "stable-device-values");
        xml.startTag(null, "brightness-configurations");
        configuration(xml, writer, typed, otherConfig, "12", "dev.vox.synthetic.unrelated-global-user");
        if (kind.equals("GLOBAL_FALLBACK")) configuration(xml, writer, typed, config, "10", "dev.vox.synthetic.fixture");
        if (variant.equals("with-global")) configuration(xml, writer, typed, otherConfig, "10", "dev.vox.synthetic.global-context");
        xml.endTag(null, "brightness-configurations");
        if (variant.equals("duplicate-global-container")) {
            xml.startTag(null, "brightness-configurations").endTag(null, "brightness-configurations");
        }
        scalar(xml, "brightness-nits-for-default-display", "600.0");
        xml.endTag(null, "display-manager-state");
        xml.endDocument();
        xml.flush();
        return bytes.toByteArray();
    }

    private static void otherDisplay(XmlSerializer xml, Object writer, Class<?> typed, Object config, String display) throws Exception {
        xml.startTag(null, "display").attribute(null, "unique-id", display);
        scalar(xml, "color-mode", "0");
        xml.startTag(null, "brightness-configurations");
        configuration(xml, writer, typed, config, "10", "dev.vox.synthetic.other-panel");
        xml.endTag(null, "brightness-configurations");
        scalar(xml, "connection-preference", "0");
        scalar(xml, "hdr-preference", "0");
        scalar(xml, "resolution-width", "1080");
        scalar(xml, "resolution-height", "2400");
        scalar(xml, "refresh-rate", "60.0");
        xml.endTag(null, "display");
    }

    private static void scalar(XmlSerializer xml, String name, String value) throws Exception {
        xml.startTag(null, name).text(value).endTag(null, name);
    }

    private static void configuration(XmlSerializer xml, Object writer, Class<?> typed, Object config, String serial, String pkg) throws Exception {
        xml.startTag(null, "brightness-configuration").attribute(null, "user-serial", serial)
                .attribute(null, "package-name", pkg);
        config.getClass().getMethod("saveToXml", typed).invoke(config, writer);
        xml.endTag(null, "brightness-configuration");
    }

    private static void reject(byte[] bytes, JSONObject effective, String label) throws Exception {
        boolean rejected = false;
        try { BrightnessProvenance.parse(bytes, "local:fixture", 10, effective); }
        catch (Exception expected) {
            rejected = true;
            String message = String.valueOf(expected.getMessage());
            require(!message.contains("dev.vox.synthetic") && !message.contains("invalid-scalar-content")
                            && !message.contains("invalid-hdr-content"),
                    "Schema diagnostics omit private attribute/scalar values: " + label);
            if (label.endsWith("unknown-display-brightness"))
                require(message.contains("/display/vendor-brightness-configuration"), "Unknown display tag path is reported");
            if (label.endsWith("unknown-configuration-child"))
                require(message.contains("/brightness-configurations/brightness-configuration-v2"), "Unknown configuration tag path is reported");
            if (label.endsWith("two-unknown-display-tags")) {
                require(expected instanceof BrightnessProvenance.StoreSchemaException,
                        "Unknown siblings have a structured diagnostic");
                require(((BrightnessProvenance.StoreSchemaException) expected).paths.length() == 2,
                        "All unknown sibling paths are reported together");
                require(!message.contains("SYNTHETIC_PRIVATE_VALUE"), "Aggregated diagnostics omit private values");
            }
            if (label.endsWith("invalid-hdr-preference") || label.endsWith("overflow-hdr-preference")
                    || label.endsWith("empty-hdr-preference") || label.endsWith("nested-hdr-brightness"))
                require(message.contains("/display/hdr-preference"), "Invalid HDR scalar path is reported");
        }
        require(rejected, "Malformed or unsupported structure must be rejected: " + label);
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }
}
