package dev.voxvargr.automation;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.Locale;

/** Only bounded numeric values and route labels enter private transfer records. */
final class TransferTelemetry {
    private TransferTelemetry() {}

    static void reset(JSONObject row) throws JSONException {
        for (String field : new String[]{"prepareMs", "sendMs", "bytesPerSecond", "tcpRetransmits",
                "path", "pathChanged", "sampledPath", "lastProgress", "sampledAt", "finalRate"}) row.remove(field);
        row.put("bytes", 0L);
    }

    static void sample(JSONObject row, JSONObject event, long now) throws JSONException {
        if (!event.has("sendMs")) return; // Older native events and preflight failures.
        for (String field : new String[]{"sendMs", "bytesPerSecond", "tcpRetransmits"}) {
            long value = event.optLong(field, -1);
            if (value >= 0) row.put(field, value);
            else row.remove(field);
        }
        String path = event.optString("path");
        if (!known(path)) path = "unknown";
        if (known(path)) {
            String previous = row.optString("sampledPath");
            if (known(previous) && !previous.equals(path)) row.put("pathChanged", true);
            row.put("sampledPath", path);
        }
        row.put("path", path).put("sampledAt", now).put("finalRate", event.has("state"));
    }

    private static boolean known(String path) {
        return "direct".equals(path) || "relay".equals(path) || "peer-relay".equals(path);
    }

    static String describe(JSONObject row, long now) {
        if (!"out".equals(row.optString("direction"))) return "";
        String state = row.optString("state");
        boolean active = "sending".equals(state);
        if ("preparing".equals(state)) return "\nPreparing source";
        if (!active && !row.has("sendMs")) return "";
        StringBuilder result = new StringBuilder("\n");
        boolean fresh = !active || (now >= row.optLong("sampledAt") && now - row.optLong("sampledAt") < 3000);
        long rate = row.optLong("bytesPerSecond", -1);
        if (rate >= 0 && fresh) {
            result.append(String.format(Locale.ROOT, "%.2f MB/s", rate / 1_000_000d));
            if (!active) result.append(row.optBoolean("finalRate") ? " average" : " last sample");
        } else result.append(active ? "Measuring speed" : "Speed unavailable");
        String path = fresh ? row.optString("path") : "";
        result.append(" · ").append(switch (path) {
            case "direct" -> "Direct";
            case "relay" -> "DERP relay";
            case "peer-relay" -> "Peer relay";
            default -> "Route unknown";
        });
        if (row.optBoolean("pathChanged")) result.append(" (changed)");
        result.append(row.optBoolean("rackTrial") ? " · RACK test" : " · Standard");
        long retries = row.optLong("tcpRetransmits", -1);
        result.append("\nVox TCP retransmissions · ").append(retries < 0 ? "Unavailable" : String.valueOf(retries));
        if (row.has("prepareMs")) result.append(String.format(Locale.ROOT, "\nPrep %.2f s", row.optLong("prepareMs") / 1000d));
        if (row.has("sendMs")) result.append(String.format(Locale.ROOT, " · Send %.2f s", row.optLong("sendMs") / 1000d));
        return result.toString();
    }
}
