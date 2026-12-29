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
    private static final float WIFI_DISJOINT_MARGIN_METERS = 2000f;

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
                .putBoolean(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, false)
                .remove(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS)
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
        String label = Place.kindLabel(kind) + " " + number;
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
                        place.longitude, place.radiusMeters, place.enabled, wifi.ssid, wifi.bssid,
                        place.vibrate));
            } else {
                updated.add(place);
            }
        }
        save(context, updated);
    }

    static void setVibrate(Context context, String id, boolean vibrate) {
        List<Place> places = load(context);
        ArrayList<Place> updated = new ArrayList<>();
        for (Place place : places) {
            updated.add(place.id.equals(id)
                    ? new Place(place.id, place.kind, place.name, place.latitude, place.longitude,
                    place.radiusMeters, place.enabled, place.wifiSsid, place.wifiBssid, vibrate)
                    : place);
        }
        save(context, updated);
    }

    static boolean hasVibratePlaces(Context context) {
        for (Place place : load(context)) {
            if (place.enabled && place.vibrate) return true;
        }
        return false;
    }

    static boolean vibrateInside(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        for (Place place : load(context)) {
            if (place.enabled && place.vibrate
                    && prefs.getBoolean(AutomationPrefs.insideKey(place.id), false)) return true;
        }
        return false;
    }

    static WifiUpdate updateInsideStatesFromWifi(Context context, List<WifiFingerprint> visibleWifi) {
        if (visibleWifi == null || visibleWifi.isEmpty()) {
            return new WifiUpdate(false, false, false, false, false);
        }
        List<Place> places = load(context);
        ArrayList<String> matchedPlaceIds = new ArrayList<>();
        for (Place place : places) {
            if (!place.enabled || !placeHasWifi(place)) {
                continue;
            }
            for (WifiFingerprint wifi : visibleWifi) {
                if (wifi.matches(place)) {
                    matchedPlaceIds.add(place.id);
                    break;
                }
            }
        }
        if (matchedPlaceIds.isEmpty()) {
            return new WifiUpdate(false, false, false, false, false);
        }
        boolean matchedWork = false;
        ArrayList<Place> enabledWorkPlaces = new ArrayList<>();
        ArrayList<Place> matchedPlaces = new ArrayList<>();
        for (Place place : places) {
            if (!place.enabled) {
                continue;
            }
            if (Place.KIND_WORK.equals(place.kind)) {
                enabledWorkPlaces.add(place);
            }
            if (matchedPlaceIds.contains(place.id)) {
                matchedPlaces.add(place);
                if (Place.KIND_WORK.equals(place.kind)) {
                    matchedWork = true;
                }
            }
        }
        boolean workPresenceResolved = matchedWork
                || matchedPlacesAreClearlyAwayFromWork(matchedPlaces, enabledWorkPlaces);
        SharedPreferences prefs = AutomationPrefs.get(context);
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        boolean vibratePresenceResolved = true;
        for (Place place : places) {
            if (!place.enabled) {
                continue;
            }
            boolean inside = matchedPlaceIds.contains(place.id);
            String key = AutomationPrefs.insideKey(place.id);
            // Partial Wi-Fi evidence cannot establish entry OR exit for a nearby quiet place.
            // Keep its previous state and let the finite location refresh resolve the boundary.
            if (!inside && PlaceSoundController.enabled(context) && place.vibrate
                    && !matchedPlacesAreClearlyAwayFromWork(matchedPlaces,
                    java.util.Collections.singletonList(place))) {
                inside = prefs.getBoolean(key, false);
                vibratePresenceResolved = false;
            }
            if (prefs.getBoolean(key, false) != inside) {
                changed = true;
            }
            editor.putBoolean(key, inside);
        }
        editor.apply();
        return new WifiUpdate(true, changed, workPresenceResolved, matchedWork, vibratePresenceResolved);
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

    private static boolean matchedPlacesAreClearlyAwayFromWork(
            List<Place> matchedPlaces,
            List<Place> workPlaces
    ) {
        if (matchedPlaces.isEmpty() || workPlaces.isEmpty()) {
            return false;
        }
        for (Place matched : matchedPlaces) {
            for (Place work : workPlaces) {
                float[] distance = new float[1];
                Location.distanceBetween(
                        matched.latitude,
                        matched.longitude,
                        work.latitude,
                        work.longitude,
                        distance
                );
                if (distance[0] <= matched.radiusMeters + work.radiusMeters
                        + WIFI_DISJOINT_MARGIN_METERS) {
                    return false;
                }
            }
        }
        return true;
    }

    static final class WifiUpdate {
        final boolean matched;
        final boolean changed;
        final boolean workPresenceResolved;
        final boolean matchedWork;
        final boolean vibratePresenceResolved;

        WifiUpdate(
                boolean matched,
                boolean changed,
                boolean workPresenceResolved,
                boolean matchedWork,
                boolean vibratePresenceResolved
        ) {
            this.matched = matched;
            this.changed = changed;
            this.workPresenceResolved = workPresenceResolved;
            this.matchedWork = matchedWork;
            this.vibratePresenceResolved = vibratePresenceResolved;
        }
    }
}
