package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.HashSet;

import static org.junit.Assert.*;

public class PixelLightEffectsTest {
    @Test public void everyPatternProducesBoundedFiniteFirmwareAlignedDarkEndingSequences() {
        assertEquals(33, new HashSet<>(java.util.Arrays.asList(PixelLightEffects.ids())).size());
        for (String pattern : PixelLightEffects.ids()) for (int minimum : new int[]{1, 33, 100, 200}) {
            JSONObject effect = PixelLightEffects.compile(pattern, 0x80bfff, 60, 1, 8, minimum, 60_000, null);
            check(effect, minimum, 60_000);
        }
    }

    @Test public void durationIterationsStayInsideCallerLeaseAtSpeedExtremes() {
        for (double speed : new double[]{0.25, 1, 4}) for (int lifetime : new int[]{264, 1_000, 5_000, 60_000, 120_000}) {
            JSONObject result = PixelLightEffects.compile("wave", 0xffffff, 100, speed, 8, 33, lifetime, null);
            check(result, 33, Math.min(60_000, lifetime));
        }
    }

    @Test public void blackSegmentsStayBlackAndBrightnessDoesNotExceedRequestedChannels() {
        JSONObject effect = PixelLightEffects.compile("solid", 0xffffff, 50, 1, 4, 33, 5_000,
                new int[]{0xff0000, 0, 0x00ff00, 0x0000ff});
        JSONArray leds = effect.optJSONArray("leds");
        assertEquals(0xff800000, leds.optJSONObject(0).optJSONArray("colors").optInt(0));
        for (int i = 0; i < 9; i++) {
            int black = leds.optJSONObject(1).optJSONArray("colors").optInt(i);
            assertEquals(0, black & 0xffffff); assertEquals(0xff, black >>> 24);
        }
    }

    @Test public void sparseHeartbeatContainsLongDarkGapAndLongIntervalDefersRenewal() {
        JSONObject six = PixelLightEffects.compile("heartbeat", 0xffffff, 50, 1, 8, 33, 30_000, null, 6_000);
        check(six, 33, 30_000);
        JSONArray times = six.optJSONArray("leds").optJSONObject(0).optJSONArray("times");
        JSONArray colors = six.optJSONArray("leds").optJSONObject(0).optJSONArray("colors");
        assertTrue(times.optLong(8) - times.optLong(7) > 5_000);
        assertEquals(0, colors.optInt(7) & 0xffffff); assertEquals(0, colors.optInt(8) & 0xffffff);
        JSONObject sixty = PixelLightEffects.compile("heartbeat", 0xffffff, 50, 1, 8, 33, 30_000, null, 60_000);
        check(sixty, 33, 30_000);
        assertEquals(1, sixty.optInt("iterations")); assertEquals(60_000, sixty.optLong("nextPulseAfterMs"));
    }

    @Test public void seededLooksRepeatWithoutAContinuouslyRunningRenderer() {
        for (String pattern : new String[]{"twinkle", "sparkle", "meter", "glitch"}) {
            JSONObject first = PixelLightEffects.compile(pattern, 0xffaa33, 40, 1, 8, 33, 10_000, null);
            JSONObject second = PixelLightEffects.compile(pattern, 0xffaa33, 40, 1, 8, 33, 10_000, null);
            assertEquals(first.toString(), second.toString());
            assertTrue(first.optInt("iterations") > 0);
        }
    }

    @Test public void rainbowColorsPreserveCometMotionAndItsDarkFrames() {
        JSONObject plain = PixelLightEffects.compile("comet", 0xff0000, 50, 1, 8, 33, 10_000, null, 0, false);
        JSONObject rainbow = PixelLightEffects.compile("comet", 0xff0000, 50, 1, 8, 33, 10_000, null, 0, true);
        check(rainbow, 33, 10_000);
        boolean changedHue = false;
        for (int led = 0; led < 8; led++) {
            JSONArray first = plain.optJSONArray("leds").optJSONObject(led).optJSONArray("colors");
            JSONArray second = rainbow.optJSONArray("leds").optJSONObject(led).optJSONArray("colors");
            for (int key = 0; key < first.length(); key++) {
                assertEquals((first.optInt(key) & 0xffffff) == 0, (second.optInt(key) & 0xffffff) == 0);
                if ((second.optInt(key) & 0x00ffff) != 0) changedHue = true;
            }
        }
        assertTrue(changedHue);
    }

    @Test public void unsupportedOrUnsafeArgumentsFailBeforeHardwareSubmission() {
        for (Runnable invalid : new Runnable[]{
                () -> PixelLightEffects.compile("unknown", 0xffffff, 50, 1, 8, 33, 1000, null),
                () -> PixelLightEffects.compile("pulse", 0xffffff, 101, 1, 8, 33, 1000, null),
                () -> PixelLightEffects.compile("pulse", 0xffffff, 50, Double.NaN, 8, 33, 1000, null),
                () -> PixelLightEffects.compile("pulse", 0xffffff, 50, 1, 0, 33, 1000, null),
                () -> PixelLightEffects.compile("pulse", 0xffffff, 50, 1, 8, 33, 100, null),
                () -> PixelLightEffects.compile("pulse", 0xffffff, 50, 1, 8, 0, 1000, null)}) {
            try { invalid.run(); fail("Unsafe sequence accepted"); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void explicitAmbientLoopsAreClosedAlignedAndBoundedByTheSoftwareColorCap() {
        for (String pattern : PixelLightEffects.ids()) for (int minimum : new int[]{1, 33, 200}) {
            JSONObject effect = PixelLightEffects.compileAmbient(pattern, 0xffffff, 90, 1, 8, minimum, true);
            assertEquals("ambient", effect.optString("kind")); assertEquals(0, effect.optInt("iterations"));
            long duration = effect.optLong("durationMs"); assertTrue(duration > 0 && duration <= 30_000);
            JSONArray leds = effect.optJSONArray("leds");
            for (int led = 0; led < leds.length(); led++) {
                JSONArray times = leds.optJSONObject(led).optJSONArray("times");
                JSONArray colors = leds.optJSONObject(led).optJSONArray("colors");
                assertTrue(times.length() <= 9); assertEquals(times.length(), colors.length());
                assertEquals(duration, times.optLong(times.length() - 1));
                assertEquals(colors.optInt(0), colors.optInt(colors.length() - 1));
                for (int key = 0; key < times.length(); key++) {
                    assertEquals(0, times.optLong(key) % minimum);
                    if (key > 0) assertTrue(times.optLong(key) > times.optLong(key - 1));
                    int color = colors.optInt(key); assertEquals(255, color >>> 24);
                    assertTrue(((color >>> 16) & 255) <= 230); assertTrue(((color >>> 8) & 255) <= 230); assertTrue((color & 255) <= 230);
                }
            }
        }
    }

    @Test public void ambientCapCannotBeBypassedAndOrdinaryEffectsRemainFiniteAndTerminalBlack() {
        try { PixelLightEffects.compileAmbient("solid", 0xffffff, 91, 1, 8, 33, false); fail(); }
        catch (IllegalArgumentException expected) { }
        JSONObject ambient = PixelLightEffects.compileAmbient("solid", 0xffffff, 90, 1, 8, 33, false);
        assertEquals(0xffe6e6e6, ambient.optJSONArray("leds").optJSONObject(0).optJSONArray("colors").optInt(0));
        JSONObject ordinary = PixelLightEffects.compile("solid", 0xffffff, 100, 1, 8, 33, 10_000, null);
        assertTrue(ordinary.optInt("iterations") > 0); assertFalse(ordinary.has("kind"));
        check(ordinary, 33, 10_000);
    }

    private static void check(JSONObject effect, int minimum, long maxLifetime) {
        long duration = effect.optLong("durationMs"); int iterations = effect.optInt("iterations");
        assertTrue(duration > 0 && duration <= 30_000); assertTrue(iterations > 0);
        assertTrue(duration * iterations <= maxLifetime);
        JSONArray leds = effect.optJSONArray("leds"); assertNotNull(leds);
        for (int led = 0; led < leds.length(); led++) {
            JSONArray times = leds.optJSONObject(led).optJSONArray("times");
            JSONArray colors = leds.optJSONObject(led).optJSONArray("colors");
            assertTrue(times.length() >= 2 && times.length() <= 9); assertEquals(times.length(), colors.length());
            assertEquals(0, times.optLong(0)); assertEquals(duration, times.optLong(times.length() - 1));
            assertEquals(0, colors.optInt(colors.length() - 1) & 0xffffff);
            for (int key = 0; key < colors.length(); key++) assertEquals(0xff, colors.optInt(key) >>> 24);
            for (int key = 0; key < times.length(); key++) {
                assertEquals(0, times.optLong(key) % minimum);
                if (key > 0) assertTrue(times.optLong(key) > times.optLong(key - 1));
            }
        }
    }
}
