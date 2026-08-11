package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class PlaceStore {
    private PlaceStore() {
    }

    static List<Place> load(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        String raw = prefs.getString(AutomationPrefs.PLACES_JSON, "[]");
        ArrayList<Place> places = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                places.add(Place.fromJson(array.getJSONObject(i)));
            }
        } catch (JSONException e) {
            AutomationPrefs.log(context, "Places could not be read: " + e.getMessage());
        }
        return places;
    }

    static void save(Context context, List<Place> places) {
        JSONArray array = new JSONArray();
        for (Place place : places) {
            try {
                array.put(place.toJson());
            } catch (JSONException ignored) {
            }
        }
        AutomationPrefs.get(context).edit()
                .putString(AutomationPrefs.PLACES_JSON, array.toString())
                .apply();
    }

    static Place add(Context context, String kind, Location location, float radiusMeters) {
        return add(context, kind, location.getLatitude(), location.getLongitude(),
                radiusMeters, location);
    }

    static Place add(Context context, String kind, double latitude, double longitude,
                     float radiusMeters, Location insideReference) {
        List<Place> places = load(context);
        int number = 1;
        for (Place place : places) {
            if (kind.equals(place.kind)) {
                number++;
            }
        }
        String label = Place.KIND_HOME.equals(kind) ? "Home " + number : "Work " + number;
        Place place = new Place(
                UUID.randomUUID().toString(),
                kind,
                label,
                latitude,
                longitude,
                radiusMeters,
                true
        );
        places.add(place);
        save(context, places);
        if (insideReference != null) {
            updateInsideFromLocation(context, place, insideReference);
        }
        return place;
    }

    static void remove(Context context, String id) {
        List<Place> places = load(context);
        ArrayList<Place> kept = new ArrayList<>();
        for (Place place : places) {
            if (!place.id.equals(id)) {
                kept.add(place);
            }
        }
        save(context, kept);
        AutomationPrefs.get(context).edit()
                .remove(AutomationPrefs.insideKey(id))
                .apply();
    }

    static void attachWifi(Context context, String id, WifiFingerprint wifi) {
        if (wifi == null || !wifi.usable()) {
            return;
        }
        List<Place> places = load(context);
        ArrayList<Place> updated = new ArrayList<>();
        for (Place place : places) {
            if (place.id.equals(id)) {
                updated.add(new Place(place.id, place.kind, place.name, place.latitude,
                        place.longitude, place.radiusMeters, place.enabled, wifi.ssid, wifi.bssid));
            } else {
                updated.add(place);
            }
        }
        save(context, updated);
    }

    static WifiUpdate updateInsideStatesFromWifi(Context context, List<WifiFingerprint> visibleWifi) {
        if (visibleWifi == null || visibleWifi.isEmpty()) {
            return new WifiUpdate(false, false);
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        boolean matchedAny = false;
        for (Place place : load(context)) {
            if (!place.enabled || !placeHasWifi(place)) {
                continue;
            }
            boolean matched = false;
            for (WifiFingerprint wifi : visibleWifi) {
                if (wifi.matches(place)) {
                    matched = true;
                    break;
                }
            }
            if (matched) {
                matchedAny = true;
                String key = AutomationPrefs.insideKey(place.id);
                if (!prefs.getBoolean(key, false)) {
                    changed = true;
                }
                editor.putBoolean(key, true);
            }
        }
        editor.apply();
        return new WifiUpdate(matchedAny, changed);
    }

    static boolean insideAny(Context context, String kind) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        for (Place place : load(context)) {
            if (place.enabled
                    && kind.equals(place.kind)
                    && prefs.getBoolean(AutomationPrefs.insideKey(place.id), false)) {
                return true;
            }
        }
        return false;
    }

    static int count(Context context, String kind) {
        int count = 0;
        for (Place place : load(context)) {
            if (kind.equals(place.kind)) {
                count++;
            }
        }
        return count;
    }

    static boolean updateInsideStatesFromLocation(Context context, Location location) {
        if (location == null) {
            return false;
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        for (Place place : load(context)) {
            if (!place.enabled) {
                continue;
            }
            float[] result = new float[1];
            Location.distanceBetween(location.getLatitude(), location.getLongitude(),
                    place.latitude, place.longitude, result);
            boolean inside = result[0] <= place.radiusMeters;
            String key = AutomationPrefs.insideKey(place.id);
            if (prefs.getBoolean(key, false) != inside) {
                changed = true;
            }
            editor.putBoolean(key, inside);
        }
        editor.apply();
        return changed;
    }

    static void updateInsideFromLocation(Context context, Place place, Location location) {
        float[] result = new float[1];
        Location.distanceBetween(location.getLatitude(), location.getLongitude(),
                place.latitude, place.longitude, result);
        AutomationPrefs.get(context).edit()
                .putBoolean(AutomationPrefs.insideKey(place.id), result[0] <= place.radiusMeters)
                .apply();
    }

    private static boolean placeHasWifi(Place place) {
        return (place.wifiSsid != null && place.wifiSsid.length() > 0)
                || (place.wifiBssid != null && place.wifiBssid.length() > 0);
    }

    static final class WifiUpdate {
        final boolean matched;
        final boolean changed;

        WifiUpdate(boolean matched, boolean changed) {
            this.matched = matched;
            this.changed = changed;
        }
    }
}
