package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class IncomingSmsReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null
                || !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) {
            return;
        }
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        long receivedAtMs = System.currentTimeMillis();
        EXECUTOR.execute(() -> {
            try {
                WorkPhoneForwarder.onIncomingSms(appContext, intent, receivedAtMs);
            } finally {
                pendingResult.finish();
            }
        });
    }
}
