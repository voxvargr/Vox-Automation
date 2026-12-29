package dev.voxvargr.automation;

/** No notification text, Google log lines, or recording content crosses this callback. */
oneway interface IPixelLightSignals {
    void onSignal(long generation, String kind, String state);
}
