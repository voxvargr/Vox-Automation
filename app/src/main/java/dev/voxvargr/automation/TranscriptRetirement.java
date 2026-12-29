package dev.voxvargr.automation;

import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;

/** Idempotent upgrade cleanup: retain saved data and peer identities; schedule no replacement transcript work. */
final class TranscriptRetirement {
    static boolean retired(){return true;}
    static void apply(Context context){
        JobScheduler jobs=context.getSystemService(JobScheduler.class);
        if(jobs!=null){jobs.cancel(0x43414c4c);jobs.cancel(0x43415554);}
        context.getSharedPreferences("call_transcript_auto",0).edit().putBoolean("enabled",false).putBoolean("work_pending",false).putBoolean("saw_offhook",false).putBoolean("paused_for_call",false).apply();
        context.stopService(new Intent(context,CallTranscriptService.class));
    }
}
