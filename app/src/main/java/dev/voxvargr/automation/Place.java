package dev.voxvargr.automation;

import org.json.JSONException;
import org.json.JSONObject;

final class Place {
    static final String KIND_HOME = "home";
    static final String KIND_WORK = "work";
    static final String KIND_QUIET = "quiet";

    final String id;
    final String kind;
    final String name;
    final double latitude;
    final double longitude;
    final float radiusMeters;
    final boolean enabled;
    final String wifiSsid;
    final String wifiBssid;
    final boolean vibrate;

    Place(String id, String kind, String name, double latitude, double longitude,
          float radiusMeters, boolean enabled) {
        this(id, kind, name, latitude, longitude, radiusMeters, enabled, "", "");
    }

    Place(String id, String kind, String name, double latitude, double longitude,
          float radiusMeters, boolean enabled, String wifiSsid, String wifiBssid) {
        this(id, kind, name, latitude, longitude, radiusMeters, enabled, wifiSsid, wifiBssid,
                KIND_QUIET.equals(kind));
    }

    Place(String id, String kind, String name, double latitude, double longitude,
          float radiusMeters, boolean enabled, String wifiSsid, String wifiBssid, boolean vibrate) {
        this.id = id;
        this.kind = kind;
        this.name = name;
        this.latitude = latitude;
        this.longitude = longitude;
        this.radiusMeters = radiusMeters;
        this.enabled = enabled;
        this.wifiSsid = wifiSsid == null ? "" : wifiSsid;
        this.wifiBssid = wifiBssid == null ? "" : wifiBssid;
        this.vibrate = vibrate;
    }

    JSONObject toJson() throws JSONException {
        JSONObject object = new JSONObject();
        object.put("id", id);
        object.put("kind", kind);
        object.put("name", name);
        object.put("latitude", latitude);
        object.put("longitude", longitude);
        object.put("radiusMeters", radiusMeters);
        object.put("enabled", enabled);
        object.put("wifiSsid", wifiSsid);
        object.put("wifiBssid", wifiBssid);
        object.put("vibrate", vibrate);
        return object;
    }

    static Place fromJson(JSONObject object) throws JSONException {
        return new Place(
                object.getString("id"),
                object.getString("kind"),
                object.optString("name", "Place"),
                object.getDouble("latitude"),
                object.getDouble("longitude"),
                (float) object.optDouble("radiusMeters", 200.0),
                object.optBoolean("enabled", true),
                object.optString("wifiSsid", ""),
                object.optString("wifiBssid", ""),
                object.has("vibrate") ? strictVibrate(object) : KIND_QUIET.equals(object.getString("kind"))
        );
    }

    private static boolean strictVibrate(JSONObject object) throws JSONException {
        Object value = object.get("vibrate");
        if (!(value instanceof Boolean)) throw new JSONException("Place vibrate must be a boolean");
        return (Boolean) value;
    }

    static String kindLabel(String kind) {
        return KIND_HOME.equals(kind) ? "Home" : KIND_WORK.equals(kind) ? "Work" : "Quiet";
    }
}
