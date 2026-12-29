package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public final class LmStudioDiagnosticsTest {
    static JSONObject report() throws Exception {
        return new JSONObject().put("schema", 1).put("source", "lmstudio")
                .put("code", "model_load_failed").put("message", "The model could not load. Try a smaller model.")
                .put("model", "fixture-model").put("severity", "error").put("runtime_state", "rejected");
    }

    @Test public void boundedReportCopiesOnlyDisplayFieldsAndKeepsRuntimeUncertainty() throws Exception {
        JSONObject source = report().put("raw_log", "private content");
        JSONObject checked = LmStudioDiagnostics.validated(source);
        assertNotNull(checked); assertFalse(checked.has("raw_log"));
        assertTrue(LmStudioDiagnostics.display(checked).contains("Try a smaller model"));
        assertFalse(LmStudioDiagnostics.display(checked).contains("unconfirmed"));
        checked.put("runtime_state", "unconfirmed");
        assertTrue(LmStudioDiagnostics.display(checked).contains("unconfirmed"));
        checked.put("runtime_state", "completed").put("severity", "warning");
        assertTrue(LmStudioDiagnostics.display(checked).startsWith("LM Studio warning:"));
    }

    @Test public void invalidOptionalReportsCannotBecomeDisplayInstructionsOrBreakLegacyStatus() throws Exception {
        assertEquals("", LmStudioDiagnostics.display(null));
        assertNull(LmStudioDiagnostics.validated(report().put("message", "private\nlog")));
        assertNull(LmStudioDiagnostics.validated(report().put("message", "x".repeat(401))));
        assertNull(LmStudioDiagnostics.validated(report().put("source", "model-output")));
        assertNull(LmStudioDiagnostics.validated(report().put("schema", "1")));
        assertNull(LmStudioDiagnostics.validated(report().put("model", 123)));
        assertNull(LmStudioDiagnostics.validated(report().put("runtime_state", "stopped")));
        assertNull(LmStudioDiagnostics.validated(report().put("severity", "execute")));
    }
}
