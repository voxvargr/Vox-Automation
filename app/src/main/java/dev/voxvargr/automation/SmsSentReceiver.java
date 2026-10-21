package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class SmsSentReceiver extends BroadcastReceiver {
    static final String ACTION_SMS_SENT =
            "dev.voxvargr.automation.ACTION_WORK_PHONE_SMS_SENT";
    static final String EXTRA_BATCH_ID = "batch_id";
    static final String EXTRA_PART_INDEX = "part_index";

    @Override
    public void onReceive(Context context, Intent intent) {
        // Late carrier callbacks cannot mutate or replay the preserved retired archive.
    }
}
