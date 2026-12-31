package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TransferTelemetryTest {
    private JSONObject row() throws Exception {
        return new JSONObject().put("direction", "out").put("state", "sending")
                .put("prepareMs", 820).put("lastProgress", 500L);
    }
    private JSONObject event(String path) throws Exception {
        return new JSONObject().put("path", path).put("sendMs", 1200L)
                .put("bytesPerSecond", 925_000).put("tcpRetransmits", 23);
    }

    @Test public void liveAndFinalRateAreDistinct() throws Exception {
        JSONObject row = row();
        TransferTelemetry.sample(row, event("direct"), 1000L);
        String live = TransferTelemetry.describe(row, 2000L);
        assertTrue(live.contains("0.93 MB/s") && live.contains("Direct"));
        assertTrue(live.contains("23") && live.contains("Prep 0.82 s") && live.contains("Send 1.20 s"));
        assertFalse(live.contains("average"));
        assertFalse(TransferTelemetry.describe(row, 5000L).contains("MB/s"));
        row.put("state", "canceled");
        assertTrue(TransferTelemetry.describe(row, 5000L).contains("last sample"));
        TransferTelemetry.sample(row, event("direct").put("state","accepted"), 2500L);
        row.put("state", "accepted");
        assertTrue(TransferTelemetry.describe(row, 5000L).contains("0.93 MB/s average"));
    }

    @Test public void changesSurviveUnknownAndRetriesResetAllSamples() throws Exception {
        JSONObject row = row();
        TransferTelemetry.sample(row, event("relay"), 1000L);
        assertTrue(TransferTelemetry.describe(row, 1000L).contains("DERP relay"));
        TransferTelemetry.sample(row, event("sensitive-input"), 1500L);
        assertFalse(row.toString().contains("sensitive-input"));
        TransferTelemetry.sample(row, event("peer-relay"), 2000L);
        assertTrue(TransferTelemetry.describe(row, 2000L).contains("Peer relay (changed)"));
        assertEquals(500L, row.getLong("lastProgress"));
        TransferTelemetry.reset(row);
        assertFalse(row.has("pathChanged") || row.has("sendMs") || row.has("tcpRetransmits")
                || row.has("lastProgress") || row.has("sampledPath") || row.has("prepareMs"));
    }

    @Test public void samplingIsNotProgressAndMissingIsNotZero() throws Exception {
        JSONObject row = row();
        TransferTelemetry.sample(row, event("direct").put("bytesPerSecond", 0).put("tcpRetransmits", -1), 7000L);
        assertEquals(500L, row.getLong("lastProgress"));
        String text = TransferTelemetry.describe(row, 7000L);
        assertTrue(text.contains("0.00 MB/s") && text.contains("Unavailable"));
        assertEquals("", TransferTelemetry.describe(row.put("direction", "in"), 7000L));
        assertEquals("", TransferTelemetry.describe(row().put("state","accepted"), 7000L));
    }
}
