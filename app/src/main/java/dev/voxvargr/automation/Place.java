package dev.voxvargr.automation;

import org.json.JSONException;
import org.json.JSONObject;

final class Place {
    static final String KIND_HOME = "home";
    static final String KIND_WORK = "work";

    final String id;
    final String kind;
    final String name;
    final double latitude;
    final double longitude;
    final float radiusMeters;
    final boolean enabled;
    final String wifiSsid;
    final String wifiBssid;

    Place(String id, String kind, String name, double latitude, double longitude,
          float radiusMeters, boolean enabled) {
        this(id, kind, name, latitude, longitude, radiusMeters, enabled, "", "");
    }

    Place(String id, String kind, String name, double latitude, double longitude,
          float radiusMeters, boolean enabled, String wifiSsid, String wifiBssid) {
        this.id = id;
        this.kind = kind;
        this.name = name;
        this.latitude = latitude;
        this.longitude = longitude;
        this.radiusMeters = radiusMeters;
        this.enabled = enabled;
        this.wifiSsid = wifiSsid == null ? "" : wifiSsid;
        this.wifiBssid = wifiBssid == null ? "" : wifiBssid;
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
                object.optString("wifiBssid", "")
        );
    }
}
