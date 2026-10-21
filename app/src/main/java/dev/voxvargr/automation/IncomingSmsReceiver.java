package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
/** Retained only so stale explicit broadcasts from an older APK have a harmless target. */
public final class IncomingSmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // SMS transport is permanently retired. No read, send, retry or fallback occurs here.
    }
}
