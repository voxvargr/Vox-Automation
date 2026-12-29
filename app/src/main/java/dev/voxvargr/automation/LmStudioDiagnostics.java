package dev.voxvargr.automation;

import org.json.JSONObject;

/** Optional, bounded PC-runtime reports. They are display data, never commands or peer authority. */
final class LmStudioDiagnostics {
    static JSONObject validated(JSONObject value) {
        if (value == null || !(value.opt("schema") instanceof Integer || value.opt("schema") instanceof Long)
                || value.optLong("schema") != 1
                || !"lmstudio".equals(value.optString("source"))) return null;
        for (String key : new String[]{"code", "message", "model", "severity", "runtime_state"})
            if (!(value.opt(key) instanceof String)) return null;
        String code = value.optString("code"), message = value.optString("message");
        String model = value.optString("model"), severity = value.optString("severity");
        String runtime = value.optString("runtime_state");
        if (!code.matches("[a-z][a-z0-9_]{0,63}") || !text(message, 400) || message.isEmpty()
                || !text(model, 200)
                || !("error".equals(severity) || "warning".equals(severity))
                || !("unconfirmed".equals(runtime) || "rejected".equals(runtime) || "completed".equals(runtime)))
            return null;
        try {
            return new JSONObject().put("schema", 1).put("source", "lmstudio")
                    .put("code", code).put("message", message).put("model", model)
                    .put("severity", severity).put("runtime_state", runtime);
        } catch (org.json.JSONException impossible) { return null; }
    }

    static String display(JSONObject value) {
        return display(value, false);
    }

    static String display(JSONObject value, boolean chatReservation) {
        JSONObject report = validated(value);
        if (report == null) return "";
        String result = "LM Studio " + report.optString("severity") + ": " + report.optString("message");
        if (!report.optString("model").isEmpty()) result += " Model: " + report.optString("model") + ".";
        if ("unconfirmed".equals(report.optString("runtime_state")))
            result += chatReservation ? " Runtime completion is unconfirmed; the PC inference reservation is retained."
                    : " Runtime completion is unconfirmed.";
        return result;
    }

    private static boolean text(String value, int maximum) {
        if (value.length() > maximum) return false;
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) return false;
        return true;
    }

    private LmStudioDiagnostics() { }
}
