package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.Assert.*;

public class PixelLightPolicyTest {
    @Test public void defaultOffAndUnselectedAppsStayDarkWithoutADeadline() throws Exception {
        PixelLightPolicy policy = new PixelLightPolicy(PixelLightConfig.defaults());
        policy.put(event("n", "chat.app", 100));
        assertFalse(policy.decide(1_000, new PixelLightPolicy.Inputs()).active);
        assertEquals(0, policy.decide(1_000, new PixelLightPolicy.Inputs()).nextAt);
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true); policy.setConfig(config);
        assertFalse(policy.decide(1_000, new PixelLightPolicy.Inputs()).active);
    }

    @Test public void arrivalUsesConfiguredLookThenQuietBaselineUsesSparseHeartbeat() throws Exception {
        JSONObject config = configured(); PixelLightPolicy policy = new PixelLightPolicy(config);
        PixelLightPolicy.Event event = event("n", "chat.app", 1_000); policy.put(event);
        PixelLightPolicy.Decision burst = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("comet", burst.pattern); assertTrue(burst.announce); assertEquals(11_000, burst.nextAt);
        PixelLightPolicy.Decision pending = policy.decide(11_000, new PixelLightPolicy.Inputs());
        assertEquals("heartbeat", pending.pattern); assertFalse(pending.announce); assertEquals(6_000, pending.heartbeatGapMs);
        event.alert = false; policy.put(event);
        assertFalse(policy.decide(2_000, new PixelLightPolicy.Inputs()).announce);
        policy.remove("n"); assertFalse(policy.hasEvents()); assertFalse(policy.decide(3_000, new PixelLightPolicy.Inputs()).active);
    }

    @Test public void textRulesOutrankExactPeopleAndMutedRulesDoNotFallBack() throws Exception {
        JSONObject config = configured(); JSONArray rules = new JSONArray();
        rules.put(new JSONObject("{\"id\":\"person\",\"kind\":\"person\",\"pkg\":\"chat.app\",\"userId\":0,\"identity\":\"stable-1\",\"color\":16711680}"));
        rules.put(new JSONObject("{\"id\":\"text\",\"kind\":\"text\",\"value\":\"urgent\",\"match\":\"text\",\"operator\":\"contains\",\"pattern\":\"flash\",\"color\":65280}"));
        config.put("rules", rules); PixelLightPolicy policy = new PixelLightPolicy(config);
        PixelLightPolicy.Event event = event("n", "chat.app", 1_000); event.personKey = "stable-1"; event.text = "URGENT delivery"; policy.put(event);
        PixelLightPolicy.Decision d = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("text", d.matchedRule); assertEquals(0x00ff00, d.color); assertEquals("flash", d.pattern);
        rules.optJSONObject(1).put("off", true); config.put("rules", rules); policy.setConfig(config);
        assertFalse(policy.decide(2_000, new PixelLightPolicy.Inputs()).active);
    }

    @Test public void matchingLabelsNeverBecomeAnIdentityAndProfilesStaySeparate() throws Exception {
        JSONObject config = configured(); config.put("rules", new JSONArray("[{\"id\":\"p\",\"kind\":\"person\",\"pkg\":\"chat.app\",\"userId\":10,\"identity\":\"Alex\",\"color\":16711680}]"));
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Event event = event("n", "chat.app", 1_000);
        event.title = "Alex"; event.userId = 10; policy.put(event);
        assertEquals("", policy.decide(2_000, new PixelLightPolicy.Inputs()).matchedRule);
        event.personKey = "Alex"; event.userId = 0; policy.put(event);
        assertEquals("", policy.decide(2_000, new PixelLightPolicy.Inputs()).matchedRule);
        event.userId = 10; policy.put(event);
        assertEquals("p", policy.decide(2_000, new PixelLightPolicy.Inputs()).matchedRule);
    }

    @Test public void simultaneousAppsUseStableTieBreaksAndSplitAnnouncementIsOptional() throws Exception {
        JSONObject config = configured(); config.put("notificationMode", "split");
        config.optJSONObject("apps").put("other.app", new JSONObject("{\"enabled\":true,\"colorMode\":\"custom\",\"color\":16711680,\"pattern\":\"wave\"}"));
        PixelLightPolicy policy = new PixelLightPolicy(config);
        policy.put(event("b", "other.app", 1_000)); policy.put(event("a", "chat.app", 1_000));
        PixelLightPolicy.Decision split = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("a", split.sourceEventId); assertFalse(split.announce); assertEquals(8, split.segmentColors.length);
        assertEquals(0x3366ff, split.segmentColors[0]); assertEquals(0xff0000, split.segmentColors[7]);
        config.put("announce", true); policy.setConfig(config);
        PixelLightPolicy.Decision arrival = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertTrue(arrival.announce); assertNull(arrival.segmentColors); assertEquals("comet", arrival.pattern);
        config.put("notificationMode", "one_led"); config.put("announce", false); policy.setConfig(config);
        PixelLightPolicy.Decision perLed = policy.decide(12_000, new PixelLightPolicy.Inputs());
        assertEquals(0x3366ff, perLed.segmentColors[0]); assertEquals(0xff0000, perLed.segmentColors[1]);
        assertEquals(0, perLed.segmentColors[2]);
    }

    @Test public void rainbowColorChoiceKeepsSelectedLookAndDoesNotRecolorOtherAppsSegments() throws Exception {
        JSONObject config = configured(); config.optJSONObject("apps").optJSONObject("chat.app").put("colorMode", "rainbow");
        PixelLightPolicy policy = new PixelLightPolicy(config); policy.put(event("n", "chat.app", 1_000));
        PixelLightPolicy.Decision arrival = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("comet", arrival.pattern); assertTrue(arrival.rainbowColors);
        PixelLightPolicy.Decision pending = policy.decide(11_000, new PixelLightPolicy.Inputs());
        assertEquals("heartbeat", pending.pattern); assertTrue(pending.rainbowColors);
        config.put("notificationMode", "split"); policy.setConfig(config);
        PixelLightPolicy.Decision split = policy.decide(12_000, new PixelLightPolicy.Inputs());
        assertFalse(split.rainbowColors); assertNotNull(split.segmentColors);
    }

    @Test public void callsOutrankGeminiAndDoNotNeedAnAppSelection() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true); config.put("gemini", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.gemini = "thinking";
        assertEquals("gemini", policy.decide(2_000, in).reason);
        PixelLightPolicy.Event call = event("call", "dialer.app", 1_000); call.kind = "call"; call.callState = "ringing"; policy.put(call);
        assertEquals("calls", policy.decide(2_000, in).reason);
        call.callState = "ongoing"; policy.put(call); assertEquals("gemini", policy.decide(2_000, in).reason);
    }

    @Test public void savedAndUnidentifiedCallersHaveSeparateLooksAndExactRulesStillWin() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("calls").put("savedPattern", "wave").put("savedColor", 0x00ff00)
                .put("unknownPattern", "beacon").put("unknownColor", 0xff0000);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Event call = event("call", "dialer.app", 1_000);
        call.kind = "call"; call.callState = "ringing"; call.title = "Alex"; policy.put(call);
        PixelLightPolicy.Decision unknown = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("beacon", unknown.pattern); assertEquals(0xff0000, unknown.color);
        call.savedContact = true; call.contactKey = "content://contacts/lookup/7"; policy.put(call);
        PixelLightPolicy.Decision saved = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("wave", saved.pattern); assertEquals(0x00ff00, saved.color);
        config.put("rules", new JSONArray("[{\"id\":\"exact\",\"kind\":\"contact\",\"userId\":0,\"identity\":\"content://contacts/lookup/7\",\"pattern\":\"comet\",\"color\":255}]"));
        policy.setConfig(config); PixelLightPolicy.Decision exact = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("comet", exact.pattern); assertEquals(0x0000ff, exact.color); assertEquals("exact", exact.matchedRule);
    }

    @Test public void globalGuardsAndCategoryPauseSuppressWithoutLosingPendingEvents() throws Exception {
        JSONObject config = configured(); PixelLightPolicy policy = new PixelLightPolicy(config); policy.put(event("n", "chat.app", 1_000));
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.rearCamera = true;
        assertEquals("camera_guard", policy.decide(2_000, in).reason);
        in.rearCamera = false; in.batterySaver = true; assertEquals("battery_saver", policy.decide(2_000, in).reason);
        in.batterySaver = false; in.screenOn = true; assertEquals("screen_on", policy.decide(2_000, in).reason);
        in.screenOn = false; config.put("pauseUntil", 5_000); policy.setConfig(config);
        assertEquals("paused", policy.decide(2_000, in).reason); assertEquals(5_000, policy.decide(2_000, in).nextAt);
        assertTrue(policy.decide(5_000, in).active); assertTrue(policy.hasEvents());
        config.put("pausedCategories", new JSONArray("[\"notifications\"]")); policy.setConfig(config);
        assertFalse(policy.decide(5_000, in).active);
    }

    @Test public void dndRankingSuppressesAlertsWhileDeliberateDndIndicatorRemainsAllowed() throws Exception {
        JSONObject config = configured(); PixelLightPolicy policy = new PixelLightPolicy(config);
        PixelLightPolicy.Event event = event("n", "chat.app", 1_000); event.allowedByDnd = false; policy.put(event);
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.dnd = true;
        assertFalse(policy.decide(2_000, in).active);
        config.optJSONObject("dndIndicator").put("enabled", true); policy.setConfig(config);
        assertEquals("dnd", policy.decide(2_000, in).reason); assertTrue(policy.decide(2_000, in).active);
        event.allowedByDnd = true; policy.put(event); assertEquals("notifications", policy.decide(2_000, in).reason);
    }

    @Test public void perRuleFaceDownAndDndControlsAreAppliedWithoutChangingOtherApps() throws Exception {
        JSONObject config = configured();
        config.put("rules", new JSONArray("[{\"id\":\"r\",\"kind\":\"text\",\"value\":\"urgent\",\"faceDownOnly\":true,\"respectDnd\":false}]"));
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Event event = event("n", "chat.app", 1_000);
        event.text = "urgent"; event.allowedByDnd = false; policy.put(event);
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.dnd = true;
        assertFalse(policy.decide(2_000, in).active); in.faceDown = true;
        assertTrue(policy.decide(2_000, in).active);
    }

    @Test public void splitLooksAndChargingGradientAffectTheSubmittedColors() throws Exception {
        JSONObject config = configured(); config.put("notificationMode", "split"); config.put("splitPattern", "rotate");
        config.put("splitBrightness", 25); config.put("splitSpeed", 2);
        PixelLightPolicy policy = new PixelLightPolicy(config); policy.put(event("n", "chat.app", 1_000));
        PixelLightPolicy.Decision split = policy.decide(2_000, new PixelLightPolicy.Inputs());
        assertEquals("orbit", split.pattern); assertEquals(25, split.brightness); assertEquals(2, split.speed, 0);
        assertEquals(0, split.heartbeatGapMs);
        policy.clear(); config.optJSONObject("battery").put("mode", "charging").put("display", "gradient"); policy.setConfig(config);
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.charging = true;
        PixelLightPolicy.Decision charging = policy.decide(3_000, in);
        assertEquals(0xff0000, charging.segmentColors[0]); assertEquals(0x00ff00, charging.segmentColors[7]);
    }

    @Test public void quietWindowsUseStartDayForOvernightAndPerRuleSchedulesWork() throws Exception {
        JSONObject quiet = new JSONObject("{\"enabled\":true,\"days\":[1],\"start\":\"22:00\",\"end\":\"06:00\"}");
        long monday23 = time(2026, 11, 2, 23), tuesday5 = time(2026, 11, 3, 5), tuesday6 = time(2026, 11, 3, 6);
        assertTrue(PixelLightPolicy.quietNow(quiet, monday23)); assertTrue(PixelLightPolicy.quietNow(quiet, tuesday5));
        assertFalse(PixelLightPolicy.quietNow(quiet, tuesday6)); assertFalse(PixelLightPolicy.quietNow(quiet, time(2026, 11, 3, 23)));
        JSONObject config = configured(); config.put("rules", new JSONArray("[{\"id\":\"q\",\"kind\":\"text\",\"value\":\"a\"}]"));
        config.optJSONArray("rules").optJSONObject(0).put("quiet", quiet);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Event event = event("n", "chat.app", monday23 - 1_000); event.text = "a"; policy.put(event);
        PixelLightPolicy.Decision d = policy.decide(monday23, new PixelLightPolicy.Inputs());
        assertFalse(d.active); assertTrue(d.nextAt > monday23);
    }

    @Test public void dndEntryAndExitSweepsAreBoundedAndCallsRetainPriority() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("dndIndicator").put("enabled", true).put("sweeps", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs();
        assertFalse(policy.decide(500, in).active); in.dnd = true;
        PixelLightPolicy.Decision entry = policy.decide(1_000, in);
        assertEquals("wave", entry.pattern); assertEquals(2_000, entry.nextAt);
        PixelLightPolicy.Event call = event("call", "dialer.app", 1_100); call.kind = "call"; call.callState = "ringing";
        policy.put(call); assertEquals("calls", policy.decide(1_200, in).reason); policy.remove("call");
        assertEquals("dnd_minus", policy.decide(2_000, in).pattern);
        in.dnd = false; PixelLightPolicy.Decision exit = policy.decide(3_000, in);
        assertEquals("orbit", exit.pattern); assertEquals(4_000, exit.nextAt);
        assertFalse(policy.decide(4_000, in).active);
    }

    @Test public void lowWarningIsOneShotOnCrossingAndChargingGaugeFollowsBattery() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("battery").put("lowEnabled", true).put("mode", "charging");
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs();
        policy.decide(1_000, in); in.batteryPercent = 19;
        assertEquals("low_battery", policy.decide(2_000, in).reason);
        assertFalse(policy.decide(7_000, in).active); assertFalse(policy.decide(8_000, in).active);
        in.charging = true; in.batteryPercent = 50;
        PixelLightPolicy.Decision half = policy.decide(9_000, in); assertEquals("charging", half.reason);
        assertEquals(0xffaa22, half.color); assertEquals(0, half.segmentColors[4]); assertEquals(0xffaa22, half.segmentColors[3]);
        in.batteryPercent = 100; assertTrue(policy.decide(10_000, in).active);
        assertFalse(policy.decide(70_000, in).active);
    }

    @Test public void cameraAndMicrophoneIndicatorsExpireAndResetOnARealStop() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true); config.put("cameraMode", "indicator"); config.put("microphone", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.camera = true; in.microphone = true;
        assertEquals("camera", policy.decide(1_000, in).reason); assertFalse(policy.decide(61_000, in).active);
        in.camera = false; in.microphone = false; policy.decide(62_000, in);
        in.microphone = true; assertEquals("microphone", policy.decide(63_000, in).reason);
    }

    @Test public void pendingExpiresAndReusedIdUpdatesWithoutAccumulatingDuplicateLights() throws Exception {
        JSONObject config = configured(); config.put("autoDismissSeconds", 60); PixelLightPolicy policy = new PixelLightPolicy(config);
        policy.put(event("n", "chat.app", 1_000)); assertTrue(policy.decide(60_999, new PixelLightPolicy.Inputs()).active);
        assertFalse(policy.decide(61_000, new PixelLightPolicy.Inputs()).active);
        policy.put(event("n", "chat.app", 62_000)); assertTrue(policy.decide(63_000, new PixelLightPolicy.Inputs()).active);
        policy.clear(); assertFalse(policy.hasEvents());
    }

    @Test public void ambientWorksImmediatelyWithoutSelectingAnAppAndReturnsAfterAlertsClear() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("ambient").put("enabled", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs();
        PixelLightPolicy.Decision baseline = policy.decide(1_000, in);
        assertTrue(baseline.active); assertTrue(baseline.ambient); assertEquals("solid", baseline.pattern);
        assertEquals(90, baseline.brightness); assertFalse(policy.hasEvents());
        config.optJSONObject("apps").put("chat.app", new JSONObject("{\"enabled\":true,\"pattern\":\"comet\"}"));
        policy.setConfig(config); policy.put(event("n", "chat.app", 2_000));
        PixelLightPolicy.Decision alert = policy.decide(2_100, in);
        assertEquals("notifications", alert.reason); assertFalse(alert.ambient); assertEquals("comet", alert.pattern);
        policy.remove("n"); assertTrue(policy.decide(2_200, in).ambient);
        PixelLightPolicy.Event call = event("c", "dialer.app", 2_200); call.kind = "call"; call.callState = "ringing"; policy.put(call);
        assertEquals("calls", policy.decide(2_300, in).reason); policy.remove("c");
        assertTrue(policy.decide(2_400, in).ambient);
    }

    @Test public void ambientAndNotificationScreenChoicesAreIndependent() throws Exception {
        JSONObject config = configured(); config.optJSONObject("ambient").put("enabled", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.screenOn = true;
        policy.put(event("n", "chat.app", 1_000));
        assertTrue(policy.decide(2_000, in).ambient); // Notifications remain screen-off-only.
        config.put("screenOffOnly", false); config.optJSONObject("ambient").put("screenOffOnly", true); policy.setConfig(config);
        PixelLightPolicy.Decision alert = policy.decide(2_000, in);
        assertTrue(alert.active); assertFalse(alert.ambient);
        policy.remove("n"); assertFalse(policy.decide(2_100, in).active);
        in.screenOn = false; assertTrue(policy.decide(2_200, in).ambient);
    }

    @Test public void ambientCannotBypassSharedPauseCameraPocketOrOrientationGuards() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("ambient").put("enabled", true); PixelLightPolicy policy = new PixelLightPolicy(config);
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.screenOn = true;
        assertTrue(policy.decide(1_000, in).ambient);
        config.put("pauseUntil", 5_000); policy.setConfig(config); assertEquals("paused", policy.decide(2_000, in).reason);
        config.put("pauseUntil", 0); policy.setConfig(config); in.rearCamera = true;
        assertEquals("camera_guard", policy.decide(2_000, in).reason); in.rearCamera = false; in.batterySaver = true;
        assertEquals("battery_saver", policy.decide(2_000, in).reason); in.batterySaver = false;
        config.put("pocket", true); policy.setConfig(config); in.pocket = true;
        assertEquals("pocket", policy.decide(2_000, in).reason); in.pocket = false;
        config.put("faceDownOnly", true); policy.setConfig(config);
        assertEquals("face_up", policy.decide(2_000, in).reason); in.faceDown = true;
        assertTrue(policy.decide(2_000, in).ambient);
    }

    @Test public void ambientDndQuietAndUnpluggedBatteryChoicesHaveExplicitIndependentGates() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("ambient").put("enabled", true); PixelLightPolicy policy = new PixelLightPolicy(config);
        PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.dnd = true;
        assertTrue(policy.decide(1_000, in).ambient);
        config.optJSONObject("ambient").put("respectDnd", true); policy.setConfig(config);
        assertFalse(policy.decide(1_000, in).active);
        in.dnd = false; long monday23 = time(2026, 11, 2, 23);
        config.put("quiet", new JSONObject("{\"enabled\":true,\"days\":[1],\"start\":\"22:00\",\"end\":\"06:00\"}"));
        policy.setConfig(config); assertFalse(policy.decide(monday23, in).active);
        config.optJSONObject("ambient").put("respectQuiet", false); policy.setConfig(config);
        assertTrue(policy.decide(monday23, in).ambient);
        in.batteryPercent = 14; assertEquals("ambient_low_battery", policy.decide(monday23, in).reason);
        in.charging = true; assertTrue(policy.decide(monday23, in).ambient);
    }

    @Test public void normalBudgetRestFallsBackToAmbientAndResumesAlertsWhenRestEnds() throws Exception {
        JSONObject config = configured(); config.optJSONObject("ambient").put("enabled", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs();
        policy.put(event("n", "chat.app", 1_000)); assertEquals("notifications", policy.decide(2_000, in).reason);
        in.normalBudgetBlocked = true;
        PixelLightPolicy.Decision resting = policy.decide(2_100, in); assertTrue(resting.active); assertTrue(resting.ambient);
        in.normalBudgetBlocked = false;
        assertEquals("notifications", policy.decide(2_200, in).reason);
        config.optJSONObject("ambient").put("enabled", false); policy.setConfig(config); in.normalBudgetBlocked = true;
        assertEquals("lighting_budget", policy.decide(2_300, in).reason); assertFalse(policy.decide(2_300, in).active);
    }

    @Test public void queuedAmbientIgnoresNormalWinnerButKeepsItsOwnDeadlineAndCommonGuards() throws Exception {
        JSONObject config = configured(); config.optJSONObject("ambient").put("enabled", true);
        config.put("quiet", new JSONObject("{\"enabled\":true,\"days\":[1],\"start\":\"22:00\",\"end\":\"06:00\"}"));
        long monday21 = time(2026, 11, 2, 21);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs();
        policy.put(event("n", "chat.app", monday21 - 1_000));
        PixelLightPolicy.Decision alert = policy.decide(monday21, in);
        PixelLightPolicy.Decision queued = policy.ambientDecision(monday21, in);
        assertTrue(queued.ambient); assertEquals(time(2026, 11, 2, 22), queued.nextAt);
        assertEquals("notifications", policy.decide(monday21, in).reason);
        assertEquals(alert.nextAt, policy.decide(monday21, in).nextAt);
        in.rearCamera = true; assertEquals("camera_guard", policy.ambientDecision(monday21, in).reason);
        in.rearCamera = false; in.batterySaver = true;
        assertEquals("battery_saver", policy.ambientDecision(monday21, in).reason);
        in.batterySaver = false; config.put("pauseUntil", monday21 + 5_000); policy.setConfig(config);
        PixelLightPolicy.Decision paused = policy.ambientDecision(monday21, in);
        assertFalse(paused.active); assertEquals(monday21 + 5_000, paused.nextAt);
    }

    @Test public void independentAmbientInspectionDoesNotStartCameraIndicatorLifetime() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true); config.put("cameraMode", "indicator");
        config.optJSONObject("ambient").put("enabled", true);
        PixelLightPolicy policy = new PixelLightPolicy(config); PixelLightPolicy.Inputs in = new PixelLightPolicy.Inputs(); in.camera = true;
        assertTrue(policy.ambientDecision(1_000, in).ambient);
        assertEquals("camera", policy.decide(2_000, in).reason);
        assertEquals("camera", policy.decide(61_000, in).reason);
        assertTrue(policy.decide(62_000, in).ambient);
    }

    private static JSONObject configured() throws Exception {
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true);
        config.optJSONObject("apps").put("chat.app", new JSONObject("{\"enabled\":true,\"pattern\":\"comet\",\"colorMode\":\"custom\",\"color\":3368703}"));
        return config;
    }
    private static PixelLightPolicy.Event event(String id, String pkg, long at) {
        PixelLightPolicy.Event event = new PixelLightPolicy.Event(); event.id = id; event.pkg = pkg; event.postedAt = at; event.alert = true; return event;
    }
    private static long time(int year, int month, int day, int hour) {
        return LocalDate.of(year, month, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
