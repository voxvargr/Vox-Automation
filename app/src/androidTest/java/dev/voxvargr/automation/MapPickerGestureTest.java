package dev.voxvargr.automation;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Real Android gesture detector with synthetic multi-pointer input; never saves a place. */
@RunWith(AndroidJUnit4.class)
public final class MapPickerGestureTest {
    private ActivityScenario<MapPickerActivity> scenario;
    private long downTime;
    private long eventTime;

    @Before public void setup() {
        assumeTrue("Disposable-emulator-only map fixture", Build.HARDWARE.contains("ranchu")
                || Build.HARDWARE.contains("goldfish"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        scenario = ActivityScenario.launch(new Intent(context, MapPickerActivity.class)
                .putExtra(MapPickerActivity.EXTRA_KIND, Place.KIND_QUIET)
                .putExtra(MapPickerActivity.EXTRA_RADIUS_METERS, 250f));
        long deadline = SystemClock.uptimeMillis() + 5000;
        AtomicBoolean ready = new AtomicBoolean();
        do {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> ready.set(map(activity).getWidth() > 0
                    && map(activity).getHeight() > 0));
            if (ready.get()) break;
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < deadline);
        assertTrue("Map was not laid out", ready.get());
        scenario.onActivity(activity -> {
            View map = map(activity);
            setField(map, "userMoved", true); // A delayed emulator GPS fix must not recenter the fixture.
            center(map, 16);
            ViewConfiguration config = ViewConfiguration.get(map.getContext());
            Log.i("MapPickerGestureTest", "map=" + map.getWidth() + "x" + map.getHeight()
                    + " minimumSpan=" + config.getScaledMinimumScalingSpan()
                    + " touchSlop=" + config.getScaledTouchSlop());
        });
    }

    @After public void cleanup() {
        if (scenario != null) scenario.close();
    }

    @Test public void spreadingAndPinchingChangeZoomContinuouslyWithoutChangingRadius() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            double start = zoom(map);
            float radius = ((Number) field(map, "radiusMeters")).floatValue();
            pinch(map, .5f, .5f, smallRadius(map), largeRadius(map));
            double spread = zoom(map);
            assertTrue("Spreading must zoom in", spread > start + .5);
            assertTrue("Pinch zoom should not jump only in whole levels",
                    Math.abs(spread - Math.rint(spread)) > .02);
            pinch(map, .5f, .5f, largeRadius(map), smallRadius(map));
            assertTrue("Pinching must zoom out", zoom(map) < spread - .5);
            assertEquals(radius, ((Number) field(map, "radiusMeters")).floatValue(), 0f);
        });
        verifyContinuousRoundTrip();
    }

    private void verifyContinuousRoundTrip() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            double initial = zoom(map);
            float cx = map.getWidth() * .5f, cy = map.getHeight() * .5f;
            float initialRadius = smallRadius(map), expandedRadius = largeRadius(map);
            beginTwo(map, cx, cy, initialRadius, 4, 9);
            moveSpan(map, cx, cy, initialRadius, expandedRadius, 4, 9);
            assertScaling(map);
            assertTrue(zoom(map) > initial + .5);
            moveSpan(map, cx, cy, expandedRadius, initialRadius, 4, 9);
            assertEquals("One continuous gesture should reverse cleanly", initial, zoom(map), .3);
            endTwo(map, cx, cy, initialRadius, 4, 9);
        });
    }

    @Test public void offCenterPinchKeepsTheGeographicPointBetweenTheFingers() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .55f, y = map.getHeight() * .37f;
            double initialZoom = zoom(map);
            double[] anchor = geographicPoint(map, x, y);
            pinch(map, .55f, .37f, smallRadius(map), map.getWidth() * .42f);
            assertTrue("Anchor assertion must follow a recognized zoom", zoom(map) > initialZoom + .2);
            assertPoint(anchor, geographicPoint(map, x, y));
        });
    }

    @Test public void movingPinchFocusCarriesTheSameGeographicAnchorWithIt() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .45f, y = map.getHeight() * .45f;
            float r = smallRadius(map);
            beginTwo(map, x, y, r, 2, 8);
            // Establish scaling before measuring the anchor, past Android's span slop.
            moveSpan(map, x, y, r, r * 1.15f, 2, 8);
            assertScaling(map);
            double[] anchor = geographicPoint(map, x, y);
            for (int step = 1; step <= 12; step++) {
                float fraction = step / 12f;
                float focusX = x + 70 * fraction, focusY = y + 45 * fraction;
                float span = r * (1.15f + .25f * fraction);
                event(map, MotionEvent.ACTION_MOVE, new int[]{2, 8},
                        new float[]{focusX - span, focusX + span}, new float[]{focusY, focusY});
            }
            assertPoint(anchor, geographicPoint(map, x + 70, y + 45));
            endTwo(map, x + 70, y + 45, r * 1.4f, 2, 8);
        });
    }

    @Test public void releasingTwoFingersNeverRecentersAsASingleFingerTap() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .52f, y = map.getHeight() * .40f;
            float r = smallRadius(map), expanded = largeRadius(map);
            double lat = latitude(map), lon = longitude(map);
            beginTwo(map, x, y, r, 3, 7);
            endTwo(map, x, y, r, 3, 7); // Even an unrecognized, motionless pinch is not a tap.
            assertEquals(lat, latitude(map), 1e-10);
            assertEquals(lon, longitude(map), 1e-10);
            beginTwo(map, x, y, r, 3, 7);
            moveSpan(map, x, y, r, expanded, 3, 7);
            assertScaling(map);
            lat = latitude(map); lon = longitude(map);
            endTwo(map, x, y, expanded, 3, 7);
            assertEquals(lat, latitude(map), 1e-10);
            assertEquals(lon, longitude(map), 1e-10);
        });
    }

    @Test public void liftingPrimaryPointerAllowsRemainingFingerToPanWithoutAJump() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .5f, y = map.getHeight() * .5f;
            float r = smallRadius(map), expanded = largeRadius(map);
            beginTwo(map, x, y, r, 5, 12);
            moveSpan(map, x, y, r, expanded, 5, 12);
            assertScaling(map);
            event(map, MotionEvent.ACTION_POINTER_UP, new int[]{5, 12},
                    new float[]{x - expanded, x + expanded}, new float[]{y, y});
            double beforeX = worldX(map), beforeY = worldY(map);
            event(map, MotionEvent.ACTION_MOVE, new int[]{12}, new float[]{x + expanded}, new float[]{y});
            assertEquals(beforeX, worldX(map), .01);
            assertEquals(beforeY, worldY(map), .01);
            event(map, MotionEvent.ACTION_MOVE, new int[]{12}, new float[]{x + expanded + 20}, new float[]{y + 20});
            assertEquals(beforeX - 20, worldX(map), .1);
            assertEquals(beforeY - 20, worldY(map), .1);
            event(map, MotionEvent.ACTION_UP, new int[]{12}, new float[]{x + expanded + 20}, new float[]{y + 20});
        });
        verifyThirdPointerHandoff();
    }

    private void verifyThirdPointerHandoff() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .5f, y = map.getHeight() * .5f;
            float r = smallRadius(map);
            beginTwo(map, x, y, r, 4, 10);
            event(map, MotionEvent.ACTION_POINTER_DOWN | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    new int[]{4, 10, 18}, new float[]{x - r, x + r, x}, new float[]{y, y, y + r});
            event(map, MotionEvent.ACTION_POINTER_UP, new int[]{4, 10, 18},
                    new float[]{x - r, x + r, x}, new float[]{y, y, y + r});
            event(map, MotionEvent.ACTION_POINTER_UP, new int[]{10, 18},
                    new float[]{x + r, x}, new float[]{y, y + r});
            double beforeX = worldX(map), beforeY = worldY(map);
            event(map, MotionEvent.ACTION_MOVE, new int[]{18}, new float[]{x}, new float[]{y + r});
            assertEquals(beforeX, worldX(map), .01);
            assertEquals(beforeY, worldY(map), .01);
            event(map, MotionEvent.ACTION_MOVE, new int[]{18}, new float[]{x + 25}, new float[]{y + r});
            assertEquals(beforeX - 25, worldX(map), .1);
            event(map, MotionEvent.ACTION_UP, new int[]{18}, new float[]{x + 25}, new float[]{y + r});
        });
    }

    @Test public void zoomLimitsAreRespectedAndButtonsStillZoomAroundTheSelectedPin() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            center(map, 18);
            for (int i = 0; i < 3; i++) pinch(map, .5f, .5f, smallRadius(map), largeRadius(map));
            assertEquals(19, zoom(map), 1e-8);
            findButton(activity.getWindow().getDecorView(), "+").performClick();
            assertEquals(19, zoom(map), 1e-8);
            center(map, 3);
            for (int i = 0; i < 3; i++) pinch(map, .5f, .5f, largeRadius(map), smallRadius(map));
            assertEquals(2, zoom(map), 1e-8);
            findButton(activity.getWindow().getDecorView(), "-").performClick();
            assertEquals(2, zoom(map), 1e-8);
            center(map, 16);
            double lat = latitude(map), lon = longitude(map);
            findButton(activity.getWindow().getDecorView(), "+").performClick();
            assertEquals(17, zoom(map), 1e-8);
            findButton(activity.getWindow().getDecorView(), "-").performClick();
            assertEquals(16, zoom(map), 1e-8);
            assertEquals(lat, latitude(map), 1e-10);
            assertEquals(lon, longitude(map), 1e-10);
            assertTrue((Boolean) field(map, "userMoved"));
        });
    }

    @Test public void existingSingleFingerTapAndDragStillChooseTheExpectedLocation() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            float x = map.getWidth() * .68f, y = map.getHeight() * .32f;
            double[] target = geographicPoint(map, x, y);
            begin(map, 6, x, y);
            event(map, MotionEvent.ACTION_UP, new int[]{6}, new float[]{x}, new float[]{y});
            assertPoint(target, new double[]{latitude(map), longitude(map)});
            double beforeX = worldX(map), beforeY = worldY(map);
            begin(map, 11, x, y);
            event(map, MotionEvent.ACTION_MOVE, new int[]{11}, new float[]{x + 60}, new float[]{y + 45});
            event(map, MotionEvent.ACTION_UP, new int[]{11}, new float[]{x + 60}, new float[]{y + 45});
            assertEquals(beforeX - 60, worldX(map), .1);
            assertEquals(beforeY - 45, worldY(map), .1);
        });
    }

    @Test public void cancelDoesNotChooseALocationAndNextTapStartsCleanly() {
        scenario.onActivity(activity -> {
            View map = map(activity);
            double lat = latitude(map), lon = longitude(map);
            float x = map.getWidth() * .7f, y = map.getHeight() * .4f;
            begin(map, 13, x, y);
            event(map, MotionEvent.ACTION_CANCEL, new int[]{13}, new float[]{x}, new float[]{y});
            assertEquals(lat, latitude(map), 1e-10);
            assertEquals(lon, longitude(map), 1e-10);
            double[] target = geographicPoint(map, x, y);
            begin(map, 16, x, y);
            event(map, MotionEvent.ACTION_UP, new int[]{16}, new float[]{x}, new float[]{y});
            assertPoint(target, new double[]{latitude(map), longitude(map)});
        });
    }

    private void pinch(View map, float xFraction, float yFraction, float start, float end) {
        float x = map.getWidth() * xFraction, y = map.getHeight() * yFraction;
        beginTwo(map, x, y, start, 1, 9);
        moveSpan(map, x, y, start, end, 1, 9);
        endTwo(map, x, y, end, 1, 9);
    }

    private static float smallRadius(View map) {
        ViewConfiguration config = ViewConfiguration.get(map.getContext());
        float radius = config.getScaledMinimumScalingSpan() / 2f + 2 * config.getScaledTouchSlop();
        assertTrue("Display must fit a real pinch above Android's minimum span", radius < largeRadius(map));
        return radius;
    }

    private static float largeRadius(View map) { return map.getWidth() * .455f; }

    private static void assertScaling(View map) {
        assertTrue("Pinch must cross Android's minimum span and scale slop before measurement",
                ((ScaleGestureDetector) field(map, "scaleDetector")).isInProgress());
    }

    private void beginTwo(View map, float x, float y, float radius, int first, int second) {
        begin(map, first, x - radius, y);
        event(map, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                new int[]{first, second}, new float[]{x - radius, x + radius}, new float[]{y, y});
    }

    private void moveSpan(View map, float x, float y, float from, float to, int first, int second) {
        for (int step = 1; step <= 16; step++) {
            float radius = from + (to - from) * step / 16f;
            event(map, MotionEvent.ACTION_MOVE, new int[]{first, second},
                    new float[]{x - radius, x + radius}, new float[]{y, y});
        }
    }

    private void endTwo(View map, float x, float y, float radius, int first, int second) {
        event(map, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                new int[]{first, second}, new float[]{x - radius, x + radius}, new float[]{y, y});
        event(map, MotionEvent.ACTION_UP, new int[]{first}, new float[]{x - radius}, new float[]{y});
    }

    private void begin(View map, int id, float x, float y) {
        downTime = SystemClock.uptimeMillis();
        eventTime = downTime;
        event(map, MotionEvent.ACTION_DOWN, new int[]{id}, new float[]{x}, new float[]{y});
    }

    private void event(View map, int action, int[] ids, float[] xs, float[] ys) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[ids.length];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[ids.length];
        for (int index = 0; index < ids.length; index++) {
            properties[index] = new MotionEvent.PointerProperties();
            properties[index].id = ids[index];
            properties[index].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coordinates[index] = new MotionEvent.PointerCoords();
            coordinates[index].x = xs[index]; coordinates[index].y = ys[index];
            coordinates[index].pressure = 1f; coordinates[index].size = .05f;
        }
        MotionEvent event = MotionEvent.obtain(downTime, eventTime += 16, action, ids.length,
                properties, coordinates, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            assertTrue("Map must consume pointer input", map.dispatchTouchEvent(event));
            ScaleGestureDetector detector = (ScaleGestureDetector) field(map, "scaleDetector");
            Log.d("MapPickerGestureTest", "action=" + action + " span=" + detector.getCurrentSpan()
                    + " scaling=" + detector.isInProgress() + " zoom=" + zoom(map));
        }
        finally { event.recycle(); }
    }

    private static void center(View map, int zoom) {
        invoke(map, "setCenter", new Class<?>[]{double.class, double.class, int.class}, 37.78, -122.42, zoom);
    }

    private static View map(MapPickerActivity activity) { return (View) field(activity, "mapView"); }
    private static double zoom(View map) { return ((Number) field(map, "zoom")).doubleValue(); }
    private static double latitude(View map) { return ((Number) field(map, "centerLatitude")).doubleValue(); }
    private static double longitude(View map) { return ((Number) field(map, "centerLongitude")).doubleValue(); }
    private static double worldX(View map) { return project(map, "lonToPixelX", longitude(map)); }
    private static double worldY(View map) { return project(map, "latToPixelY", latitude(map)); }
    private static double project(View map, String method, double coordinate) {
        return ((Number) invoke(map, method, new Class<?>[]{double.class, double.class}, coordinate, zoom(map))).doubleValue();
    }

    /** Observe the location under a view point using the map's projection, independent of gesture arithmetic. */
    private static double[] geographicPoint(View map, float x, float y) {
        double lon = project(map, "pixelXToLon", worldX(map) + x - map.getWidth() / 2.0);
        double lat = project(map, "pixelYToLat", worldY(map) + y - map.getHeight() / 2.0);
        return new double[]{lat, lon};
    }

    private static void assertPoint(double[] expected, double[] actual) {
        assertEquals("Latitude under the gesture focus moved", expected[0], actual[0], 1e-7);
        assertEquals("Longitude under the gesture focus moved", expected[1], actual[1], 1e-7);
    }

    private static Button findButton(View view, String label) {
        if (view instanceof Button && label.contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                Button found = findButton(group.getChildAt(index), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Object field(Object owner, String name) {
        try { Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    private static void setField(Object owner, String name, Object value) {
        try { Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    private static Object invoke(Object owner, String name, Class<?>[] types, Object... values) {
        try { Method method = owner.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(owner, values); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
}
