package dev.voxvargr.automation;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public final class PlaceTest {
    @Test public void existingHomeAndWorkDoNotOptIntoVibrate() throws Exception {
        for (String kind : new String[]{Place.KIND_HOME, Place.KIND_WORK}) {
            JSONObject legacy = place(kind, false).toJson();
            legacy.remove("vibrate");
            assertFalse(Place.fromJson(legacy).vibrate);
        }
    }

    @Test public void quietDefaultsToVibrateAndExplicitOptOutSurvivesReload() throws Exception {
        Place quiet = new Place("q", Place.KIND_QUIET, "Quiet 1", 1, 2, 250, true);
        assertTrue(quiet.vibrate);
        JSONObject json = quiet.toJson();
        json.put("vibrate", false);
        assertFalse(Place.fromJson(json).vibrate);
    }

    @Test public void homeOptInAndWifiDetailsSurviveRoundTrip() throws Exception {
        Place restored = Place.fromJson(place(Place.KIND_HOME, true).toJson());
        assertTrue(restored.vibrate);
        assertEquals(Place.KIND_HOME, restored.kind);
        assertEquals("example", restored.wifiSsid);
        assertEquals("00:11:22:33:44:55", restored.wifiBssid);
    }

    @Test public void malformedVibrateCannotSilentlyBecomeAnOptIn() throws Exception {
        for (Object invalid : new Object[]{"true", 1, JSONObject.NULL}) {
            JSONObject json = place(Place.KIND_WORK, false).toJson().put("vibrate", invalid);
            try {
                Place.fromJson(json);
                fail("Malformed vibrate accepted: " + invalid);
            } catch (JSONException expected) {
                // Corrupt data must be reported by PlaceStore instead of changing sound behavior.
            }
        }
    }

    private static Place place(String kind, boolean vibrate) {
        return new Place("p", kind, "Saved place", 1, 2, 250, true,
                "example", "00:11:22:33:44:55", vibrate);
    }
}
