package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class PixelLightConfigTest {
    @Test public void defaultsAreOffAndValidAndNormalizationDoesNotShareMutableObjects() throws Exception {
        JSONObject defaults = PixelLightConfig.defaults();
        assertFalse(defaults.optBoolean("enabled")); assertEquals("", PixelLightConfig.validate(defaults));
        assertEquals(90, defaults.getInt("brightness")); assertEquals(90, defaults.getInt("splitBrightness"));
        assertEquals(90, defaults.getJSONObject("ambient").getInt("brightness"));
        JSONObject normalized = PixelLightConfig.normalize(defaults);
        defaults.optJSONObject("battery").put("mode", "charging");
        assertEquals("off", normalized.optJSONObject("battery").optString("mode"));
    }

    @Test public void malformedRecognizedValuesCannotBecomeTruthyOrReachHardware() throws Exception {
        for (JSONObject invalid : new JSONObject[]{new JSONObject("{\"enabled\":\"false\"}"),
                new JSONObject("{\"brightness\":101}"), new JSONObject("{\"speed\":0}"),
                new JSONObject("{\"heartbeatSeconds\":1}"), new JSONObject("{\"defaultPattern\":\"arbitrary\"}"),
                new JSONObject("{\"apps\":[]}"), new JSONObject("{\"quiet\":{\"enabled\":true,\"days\":[1,1]}}"),
                new JSONObject("{\"quiet\":{\"start\":\"24:00\"}}")}) {
            assertFalse(invalid.toString(), PixelLightConfig.validate(invalid).isEmpty());
            try { PixelLightConfig.normalize(invalid); fail("Invalid configuration accepted"); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void schemaStripsUnknownFieldsAndNormalizesSupportedAliases() throws Exception {
        JSONObject raw = new JSONObject("{\"unknown\":true,\"notificationMode\":\"per_led\",\"apps\":{\"a.b\":{\"enabled\":true,\"arbitraryShell\":\"x\"}}}");
        JSONObject normalized = PixelLightConfig.normalize(raw);
        assertFalse(normalized.has("unknown")); assertFalse(normalized.optJSONObject("apps").optJSONObject("a.b").has("arbitraryShell"));
        assertEquals("one_led", normalized.optString("notificationMode"));
    }

    @Test public void stablePersonRulesRequireAnExplicitProfileAndPackage() throws Exception {
        JSONObject raw = new JSONObject("{\"rules\":[{\"id\":\"r\",\"kind\":\"person\",\"identity\":\"shortcut-7\"}]}");
        assertFalse(PixelLightConfig.validate(raw).isEmpty());
        JSONObject rule = raw.optJSONArray("rules").optJSONObject(0); rule.put("pkg", "chat.app"); rule.put("userId", 10);
        assertEquals("", PixelLightConfig.validate(raw));
        raw.optJSONArray("rules").put(new JSONObject(rule.toString()));
        assertFalse(PixelLightConfig.validate(raw).isEmpty());
    }

    @Test public void weekdaysAndPerRuleQuietSchedulesSurviveNormalization() throws Exception {
        JSONObject raw = new JSONObject("{\"rules\":[{\"id\":\"t\",\"kind\":\"text\",\"value\":\"urgent\",\"quiet\":{\"enabled\":true,\"days\":[1,5],\"start\":\"22:00\",\"end\":\"06:00\"}}]}");
        JSONObject q = PixelLightConfig.normalize(raw).optJSONArray("rules").optJSONObject(0).optJSONObject("quiet");
        assertTrue(q.optBoolean("enabled")); assertEquals(2, q.optJSONArray("days").length());
    }

    @Test public void contactIdentityCannotAccidentallyCrossAProfileBoundary() throws Exception {
        JSONObject config = new JSONObject("{\"rules\":[{\"id\":\"c\",\"kind\":\"contact\",\"identity\":\"content://contacts/lookup/7\"}]}");
        assertFalse(PixelLightConfig.validate(config).isEmpty());
        config.optJSONArray("rules").optJSONObject(0).put("userId", 0);
        assertEquals("", PixelLightConfig.validate(config));
    }

    @Test public void callerClassesInheritLegacyFallbackAndRejectUnknownPatterns() throws Exception {
        JSONObject config = PixelLightConfig.normalize(new JSONObject("{\"calls\":{\"pattern\":\"wave\",\"color\":1122867}}"));
        JSONObject calls = config.optJSONObject("calls");
        assertEquals("wave", calls.optString("savedPattern")); assertEquals("wave", calls.optString("unknownPattern"));
        assertEquals(0x112233, calls.optInt("savedColor")); assertEquals(0x112233, calls.optInt("unknownColor"));
        calls.put("savedPattern", "not-a-pattern"); assertFalse(PixelLightConfig.validate(config).isEmpty());
    }

    @Test public void dndIndicatorsAllowFiveMinutesButRejectAnUnboundedDuration() throws Exception {
        JSONObject config = new JSONObject("{\"dndIndicator\":{\"durationSeconds\":300}}");
        assertEquals("", PixelLightConfig.validate(config));
        config.optJSONObject("dndIndicator").put("durationSeconds", 301);
        assertFalse(PixelLightConfig.validate(config).isEmpty());
    }

    @Test public void oldSettingsGainDisabledAmbientAndAmbientBrightnessHasItsOwnSoftwareCap() throws Exception {
        JSONObject normalized = PixelLightConfig.normalize(new JSONObject("{\"enabled\":true,\"brightness\":70}"));
        JSONObject ambient = normalized.optJSONObject("ambient");
        assertFalse(ambient.optBoolean("enabled")); assertEquals(90, ambient.optInt("brightness"));
        assertEquals(70, normalized.optInt("brightness"));
        ambient.put("enabled", true).put("brightness", 90);
        assertEquals("", PixelLightConfig.validate(normalized));
        ambient.put("brightness", 91); assertFalse(PixelLightConfig.validate(normalized).isEmpty());
        ambient.put("brightness", 10).put("colorMode", "icon");
        assertFalse(PixelLightConfig.validate(normalized).isEmpty());
    }

    @Test public void brightnessUpgradeChangesOnlyRequestedValuesAndRetainsNestedOverrides() throws Exception {
        JSONObject source = new JSONObject("{\"enabled\":true,\"brightness\":50,\"splitBrightness\":37,"
                + "\"ambient\":{\"enabled\":false,\"brightness\":25,\"color\":1193046},"
                + "\"apps\":{\"chat.app\":{\"enabled\":false,\"brightness\":0,\"color\":1122867},\"other.app\":{\"enabled\":true}},"
                + "\"rules\":[{\"id\":\"r\",\"kind\":\"person\",\"pkg\":\"chat.app\",\"userId\":10,\"identity\":\"exact-person\",\"brightness\":12}],"
                + "\"calls\":{\"enabled\":false,\"brightness\":38},\"dndIndicator\":{\"enabled\":true,\"brightness\":42},"
                + "\"privateFutureField\":{\"unchanged\":true}}");
        String before = source.toString();
        JSONObject expected = new JSONObject(before);
        expected.put("brightness", 90).put("splitBrightness", 90);
        expected.getJSONObject("ambient").put("brightness", 90);
        expected.getJSONObject("apps").getJSONObject("chat.app").put("brightness", 90);
        expected.getJSONArray("rules").getJSONObject(0).put("brightness", 90);
        expected.getJSONObject("calls").put("brightness", 90);
        expected.getJSONObject("dndIndicator").put("brightness", 90);
        JSONObject migrated = PixelLightConfig.migrateBrightness90(source);
        assertEquals(before, source.toString());
        assertEquals(expected.toString(), migrated.toString());
        assertFalse(migrated.getJSONObject("apps").getJSONObject("other.app").has("brightness"));
        JSONObject normalized = PixelLightConfig.normalize(migrated);
        assertEquals(90, normalized.getJSONObject("calls").getInt("brightness"));
        assertEquals(90, normalized.getJSONObject("dndIndicator").getInt("brightness"));
        assertEquals(10, normalized.getJSONArray("rules").getJSONObject(0).getInt("userId"));
        assertFalse(normalized.getJSONObject("calls").getBoolean("enabled"));
    }

    @Test public void brightnessUpgradeRefusesMalformedValuesBeforeRepairingAnything() throws Exception {
        JSONObject invalid = new JSONObject("{\"brightness\":\"bad\",\"ambient\":{\"brightness\":10}}");
        String before = invalid.toString();
        try { PixelLightConfig.migrateBrightness90(invalid); fail("Malformed stored choices must be preserved"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(before, invalid.toString());
    }
}
