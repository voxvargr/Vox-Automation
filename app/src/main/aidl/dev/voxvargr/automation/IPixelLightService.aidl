package dev.voxvargr.automation;

import android.os.IBinder;
import dev.voxvargr.automation.IPixelLightSignals;

/** Private protocol shared only by Vox and its explicitly selected privileged service. */
interface IPixelLightService {
    String probe() = 0;
    String openSession(IBinder client, long generation) = 1;
    String applyEffect(long generation, String json) = 2;
    String stop(long generation) = 3;
    String close(long generation) = 4;
    String updateStockSettings(String expectedJson, boolean disable) = 5;
    void detectors(long generation, boolean camera, boolean microphone, boolean gemini,
                   IPixelLightSignals callback) = 6;
    // Slot 7 is reserved; the explicit acceptance-test transaction has its own stable ID.
    void terminateForTest(long generation) = 8;
    String applyAmbient(long generation, String json) = 9;
    String applyWithAmbient(long generation, String foregroundJson, String ambientJson) = 10;
    // Shizuku's documented user-service destruction transaction.
    void destroy() = 16777114;
}
