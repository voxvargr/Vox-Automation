package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Malformed IPC must be rejected before a privileged hardware call is attempted. */
public final class PixelLightBackendTest {
    private static JSONObject valid() throws Exception {
        JSONArray leds = new JSONArray();
        for (int index = 0; index < 8; index++) {
            leds.put(new JSONObject().put("times", new JSONArray(new long[]{0, 330, 660}))
                    .put("colors", new JSONArray(new int[]{0xff00ff00, 0xff0000ff, 0xff000000})));
        }
        return new JSONObject().put("durationMs", 660).put("iterations", 10)
                .put("linear", true).put("leds", leds);
    }

    private static void rejected(JSONObject value) {
        try { PixelLightBackend.EffectSpec.parse(value.toString(), 8, 33); fail("Malformed effect accepted"); }
        catch (IllegalArgumentException expected) { }
    }

    private static JSONObject ambient() throws Exception {
        JSONArray leds = new JSONArray();
        for (int index = 0; index < 8; index++) {
            leds.put(new JSONObject().put("times", new JSONArray(new long[]{0, 330, 660}))
                    .put("colors", new JSONArray(new int[]{0xff101820, 0xff304040, 0xff101820})));
        }
        return new JSONObject().put("kind", "ambient").put("durationMs", 660).put("iterations", 0)
                .put("linear", true).put("leds", leds);
    }

    private static void ambientRejected(JSONObject value) {
        try { PixelLightBackend.EffectSpec.parseAmbient(value.toString(), 8, 33); fail("Malformed ambient effect accepted"); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void ambientHasItsOwnExplicitBoundedInfiniteProtocol() throws Exception {
        JSONObject ambient = ambient();
        PixelLightBackend.EffectSpec parsed = PixelLightBackend.EffectSpec.parseAmbient(ambient.toString(), 8, 33);
        assertEquals(0, parsed.iterations);
        assertEquals(parsed.colors[0][0], parsed.colors[0][2]);
        rejected(ambient); // The ordinary alert endpoint must still refuse infinite playback.
        ambientRejected(ambient().put("iterations", 1));
        ambientRejected(ambient().put("iterations", -1));
        JSONObject untyped = ambient(); untyped.remove("kind"); ambientRejected(untyped);
    }

    @Test public void ambientRejectsBrightTransparentAndOpenLoopFrames() throws Exception {
        JSONObject value = ambient();
        value.getJSONArray("leds").getJSONObject(4).getJSONArray("colors").put(1, 0xffe6e6e6);
        PixelLightBackend.EffectSpec.parseAmbient(value.toString(), 8, 33);
        for (int color : new int[]{0xffe73030, 0xff30e730, 0xff3030e7}) {
            value.getJSONArray("leds").getJSONObject(4).getJSONArray("colors").put(1, color);
            ambientRejected(value);
        }
        value = ambient();
        value.getJSONArray("leds").getJSONObject(4).getJSONArray("colors").put(1, 0x00101010);
        ambientRejected(value);
        value = ambient();
        value.getJSONArray("leds").getJSONObject(4).getJSONArray("colors").put(2, 0xff101821);
        ambientRejected(value);
    }

    @Test public void ambientRejectsLongLoopsAndHalPointOverflow() throws Exception {
        ambientRejected(ambient().put("durationMs", 30_030));
        JSONObject value = ambient();
        value.getJSONArray("leds").getJSONObject(0)
                .put("times", new JSONArray(new long[]{0, 33, 66, 99, 132, 165, 198, 231, 264, 660}))
                .put("colors", new JSONArray(new int[]{0xff101010, 0xff101010, 0xff101010, 0xff101010,
                        0xff101010, 0xff101010, 0xff101010, 0xff101010, 0xff101010, 0xff101010}));
        ambientRejected(value);
    }

    @Test public void finiteForegroundQueuesAmbientAndStopCannotResurrectIt() throws Exception {
        PixelLightBackend.EffectSpec foreground = PixelLightBackend.EffectSpec.parse(valid().toString(), 8, 33);
        PixelLightBackend.EffectSpec ambient = PixelLightBackend.EffectSpec.parseAmbient(ambient().toString(), 8, 33);
        PixelLightBackend.EffectSpec black = black();
        QueueModel queue = new QueueModel();
        PixelLightBackend.EffectDispatch.withAmbient(queue, foreground, ambient);
        assertSame(foreground, queue.current); assertSame(ambient, queue.pending);
        queue.finish(); assertSame(ambient, queue.current);
        PixelLightBackend.EffectDispatch.withAmbient(queue, foreground, ambient);
        assertTrue(PixelLightBackend.EffectDispatch.stop(queue, black));
        assertSame(black, queue.current); assertSame(black, queue.pending);
        queue.finish(); assertSame(black, queue.current);
        queue.finish(); assertNull(queue.current);
    }

    @Test public void changingAmbientAndReturningToFiniteReplaceThePendingSlot() throws Exception {
        PixelLightBackend.EffectSpec foreground = PixelLightBackend.EffectSpec.parse(valid().toString(), 8, 33);
        PixelLightBackend.EffectSpec first = PixelLightBackend.EffectSpec.parseAmbient(ambient().toString(), 8, 33);
        PixelLightBackend.EffectSpec second = PixelLightBackend.EffectSpec.parseAmbient(ambient().toString(), 8, 33);
        PixelLightBackend.EffectSpec black = black();
        QueueModel queue = new QueueModel();
        PixelLightBackend.EffectDispatch.withAmbient(queue, foreground, first);
        PixelLightBackend.EffectDispatch.ambient(queue, second);
        assertSame(second, queue.current); assertSame(second, queue.pending);
        PixelLightBackend.EffectDispatch.foreground(queue, foreground, black);
        assertSame(foreground, queue.current); assertSame(black, queue.pending);
        queue.finish(); assertSame(black, queue.current);
    }

    @Test public void failedQueueCleanupStillAttemptsImmediateBlackAndReportsUncertainty() {
        boolean[] immediate = {false};
        assertFalse(PixelLightBackend.EffectDispatch.stop((effect, preemptive) -> {
            if (!preemptive) throw new IllegalStateException("Synthetic queue refusal");
            immediate[0] = true;
        }, black()));
        assertTrue(immediate[0]);
    }

    private static PixelLightBackend.EffectSpec black() {
        long[][] times = new long[8][]; int[][] colors = new int[8][];
        for (int led = 0; led < 8; led++) {
            times[led] = new long[]{0, 33}; colors[led] = new int[]{0xff000000, 0xff000000};
        }
        return new PixelLightBackend.EffectSpec(33, 1, false, times, colors);
    }

    /** Only checks our command plan under the documented single-slot semantics, not real hardware. */
    private static final class QueueModel implements PixelLightBackend.EffectDispatch.Sender {
        PixelLightBackend.EffectSpec current, pending;
        @Override public void send(PixelLightBackend.EffectSpec effect, boolean preemptive) {
            if (preemptive) current = effect; else pending = effect;
        }
        void finish() { current = pending; pending = null; }
    }

    @Test public void finiteAlignedEffectIsAccepted() throws Exception {
        PixelLightBackend.EffectSpec result = PixelLightBackend.EffectSpec.parse(valid().toString(), 8, 33);
        assertEquals(660, result.durationMs);
        assertEquals(10, result.iterations);
        assertEquals(0xff000000, result.colors[7][2]);
    }

    @Test public void refusesInfiniteOrOversizedIterationCounts() throws Exception {
        rejected(valid().put("iterations", 0));
        rejected(valid().put("iterations", -1));
        rejected(valid().put("iterations", 91));
        rejected(valid().put("iterations", Long.MAX_VALUE));
    }

    @Test public void refusesMisalignedOrNonIntegralTimes() throws Exception {
        JSONObject value = valid();
        value.getJSONArray("leds").getJSONObject(3).getJSONArray("times").put(1, 331);
        rejected(value);
        rejected(valid().put("durationMs", "660"));
        rejected(valid().put("durationMs", 660.5));
    }

    @Test public void refusesMissingOrExtraLeds() throws Exception {
        JSONObject value = valid();
        value.getJSONArray("leds").remove(7);
        rejected(value);
        value = valid();
        value.getJSONArray("leds").put(value.getJSONArray("leds").get(0));
        rejected(value);
    }

    @Test public void everyLedMustEndBlackAtTheSameDeadline() throws Exception {
        JSONObject value = valid();
        value.getJSONArray("leds").getJSONObject(7).getJSONArray("colors").put(2, 0xff010000);
        rejected(value);
        value = valid();
        value.getJSONArray("leds").getJSONObject(7).getJSONArray("times").put(2, 627);
        rejected(value);
    }

    @Test public void refusesHalKeyframeOverflowAndDuplicateTimes() throws Exception {
        JSONObject value = valid();
        value.getJSONArray("leds").getJSONObject(0)
                .put("times", new JSONArray(new long[]{0, 33, 66, 99, 132, 165, 198, 231, 264, 660}))
                .put("colors", new JSONArray(new int[10]));
        rejected(value);
        value = valid();
        value.getJSONArray("leds").getJSONObject(0).getJSONArray("times").put(1, 0);
        rejected(value);
    }
}
