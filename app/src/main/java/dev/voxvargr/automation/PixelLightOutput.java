package dev.voxvargr.automation;

import org.json.JSONObject;

/** Narrow effect sink shared by the coordinator and its privileged connection. */
interface PixelLightOutput {
    JSONObject apply(long generation, JSONObject effect);
    JSONObject stop(long generation);
    default JSONObject applyAmbient(long generation, JSONObject effect) {
        return unsupported();
    }
    default JSONObject applyWithAmbient(long generation, JSONObject effect, JSONObject ambient) {
        return unsupported();
    }
    private static JSONObject unsupported() {
        JSONObject value = new JSONObject();
        try { value.put("ok", false).put("status", "ambient_output_unavailable"); } catch (Exception ignored) { }
        return value;
    }
}
