package dev.voxvargr.automation;

import static dev.voxvargr.automation.PhonePlusHealth.Root;

import android.Manifest;
import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class PhonePlusMonitor {
    static final int JOB = 0x50504c00;
    static final String CHANNEL = "phoneplus_health";
    static final long[] DELAYS = {45_000, 120_000, 360_000};
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final int MANUAL = -1, REPAIR_ONCE = -2;
    private static Run active;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("phoneplus-health", Context.MODE_PRIVATE);
    }

    static int boot(Context c) {
        try { return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (RuntimeException inaccessible) { return -1; }
    }

    static boolean unlocked(Context c) {
        return c.getSystemService(UserManager.class).isUserUnlocked();
    }

    static synchronized void enabled(Context c, boolean enabled) {
        if (active != null) active.stopped = true;
        SharedPreferences.Editor edit = prefs(c).edit().putBoolean("enabled", enabled)
                .putBoolean("auto", false).remove("alert").remove("pending").remove("scheduled")
                .remove("canRepair").remove("status").remove("last").remove("issue")
                .remove("lastBoot").remove("outcome").remove("report").remove("phoneVerified");
        edit.apply();
        cancelJobs(c);
        c.getSystemService(NotificationManager.class).cancel(JOB);
        if (enabled) {
            channel(c);
            manual(c);
        }
    }

    static void event(Context c, String action) {
        boolean bootEvent = Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_USER_UNLOCKED.equals(action);
        if (!bootEvent && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!unlocked(c) || !prefs(c).getBoolean("enabled", false)) return;
        if (bootEvent) {
            int current = boot(c);
            if (current >= 0 && prefs(c).getInt("received", -2) == current) return;
            prefs(c).edit().putInt("received", current).apply();
        }
        request(c, true);
    }

    static void resume(Context c) {
        if (!unlocked(c) || !prefs(c).getBoolean("enabled", false)) return;
        request(c, false);
        SharedPreferences p = prefs(c);
        if (p.getInt("lastBoot", -2) == boot(c) && !p.contains("pending") && !p.contains("scheduled"))
            notifyIssue(c, p.getString("issue", ""));
    }

    static boolean due(int boot, int lastBoot, long now, long last, boolean event) {
        if (last < 0 || boot != lastBoot || now < last) return true;
        return now - last >= (event ? 10 * 60_000L : 6 * 60 * 60_000L);
    }

    private static synchronized void request(Context c, boolean event) {
        SharedPreferences p = prefs(c);
        if (active != null || !p.getBoolean("enabled", false)) return;
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        for (int i = 0; i < DELAYS.length; i++) if (jobs.getPendingJob(JOB + i) != null) return;
        if (p.contains("pending") || p.contains("scheduled")
                || due(boot(c), p.getInt("lastBoot", -2), SystemClock.elapsedRealtime(), p.getLong("last", -1), event))
            schedule(c, 0);
    }

    private static void schedule(Context c, int step) {
        boolean ok;
        try {
            JobInfo job = new JobInfo.Builder(JOB + step, new ComponentName(c, PhonePlusJob.class))
                    .setMinimumLatency(DELAYS[step])
                    .setOverrideDeadline(DELAYS[step] + 30_000).build();
            ok = c.getSystemService(JobScheduler.class).schedule(job) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException limited) { ok = false; }
        prefs(c).edit().putString("scheduled", ok
                ? "Pending · Android may defer check " + (step + 1) + " of " + DELAYS.length + "."
                : "Scheduling unavailable. Use Check now.").apply();
    }

    private static void cancelJobs(Context c) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        for (int i = 0; i < DELAYS.length; i++) jobs.cancel(JOB + i);
    }

    static void manual(Context c) { manual(c, false); }

    static synchronized void manual(Context c, boolean repairOnce) {
        if (!unlocked(c) || (active != null && !active.stopped)) return;
        cancelJobs(c);
        begin(c, repairOnce ? REPAIR_ONCE : MANUAL, () -> {});
    }

    static synchronized Run begin(Context c, int step, Runnable finished) {
        if ((active != null && !active.stopped) || !unlocked(c)
                || (step >= 0 && !prefs(c).getBoolean("enabled", false))) return null;
        Run run = new Run();
        active = run;
        Context app = c.getApplicationContext();
        prefs(c).edit().remove("scheduled").remove("canRepair").putString("pending", "Checking Phone+…").apply();
        WORK.execute(() -> {
            try {
                if (!run.stopped) perform(app, run, step);
            } catch (RuntimeException failed) {
                synchronized (PhonePlusMonitor.class) {
                    if (!run.stopped) prefs(app).edit().remove("pending").remove("report")
                            .remove("outcome").remove("issue").putInt("lastBoot", boot(app))
                            .putLong("time", System.currentTimeMillis()).putString("status",
                            "Check incomplete. Review root access and try again.").apply();
                }
            } finally {
                synchronized (PhonePlusMonitor.class) {
                    if (active == run) active = null;
                }
                finished.run();
            }
        });
        return run;
    }

    static final class Run { volatile boolean stopped; }

    static synchronized boolean running() { return active != null && !active.stopped; }

    static boolean eligible(int currentBoot, int previousBoot, boolean authorized, PhonePlusHealth h) {
        return currentBoot >= 0 && previousBoot != currentBoot && authorized && h.canRepair();
    }

    private static void perform(Context c, Run run, int step) {
        SharedPreferences p = prefs(c);
        int boot = boot(c);
        boolean rootAllowed = step < 0 || p.getBoolean("rootAllowed", false);
        PhonePlusHealth h = PhonePlusProbe.read(c, rootAllowed);
        String outcome = "";
        boolean attempt;
        synchronized (PhonePlusMonitor.class) {
            if (run.stopped) return;
            if (h.root != Root.PAUSED) p.edit().putBoolean("rootAllowed", h.root == Root.OK).apply();
            // Commit the attempt before sending any command. Never repeat an uncertain grant on this boot.
            attempt = eligible(boot, p.getInt("attempt", -1),
                    step == REPAIR_ONCE || p.getBoolean("enabled", false) && p.getBoolean("auto", false)
                            && !p.getBoolean("uncertain", false), h)
                    && p.edit().putInt("attempt", boot).putBoolean("uncertain", true)
                            .putString("pending", "Checking and restoring missing grants…").commit();
        }
        if (attempt && !run.stopped) {
            boolean accepted = PhonePlusRoot.activate();
            if (run.stopped) return;
            h = PhonePlusProbe.read(c, accepted);
            boolean verified = accepted && h.grantsVerified();
            outcome = verified ? "Verified · restored missing Phone+ grants."
                    : "Action unverified. Review in the root manager and check again. No automatic retry this boot.";
            p.edit().putBoolean("uncertain", !verified).putBoolean("rootAllowed", h.root == Root.OK).apply();
        } else if (h.grantsVerified()) {
            p.edit().putBoolean("uncertain", false).apply();
            if (step == REPAIR_ONCE) outcome = "Verified · no missing grants. Nothing changed.";
        } else if (h.canRepair() && p.getInt("attempt", -1) == boot) {
            outcome = "Already attempted this boot. Review the module Action manually.";
        } else if (step == REPAIR_ONCE) {
            outcome = "Repair blocked. Review the current setup below.";
        }
        synchronized (PhonePlusMonitor.class) {
            if (run.stopped) return;
            boolean retry = step >= 0 && step + 1 < DELAYS.length && h.retry() && !attempt;
            String issue = h.issue();
            p.edit().putString("status", issue.isEmpty() ? "Phone+ setup verified" : issue)
                    .putBoolean("phoneVerified", h.phone == PhonePlusHealth.App.EXACT)
                    .putString("report", h.report()).putString("outcome", outcome)
                    .putString("issue", issue).putInt("lastBoot", boot)
                    .putLong("last", SystemClock.elapsedRealtime()).putLong("time", System.currentTimeMillis())
                    .putBoolean("canRepair", h.canRepair()).remove("pending").apply();
            if (retry) schedule(c, step + 1);
            else if (p.getBoolean("enabled", false)) notifyIssue(c, issue);
        }
    }

    private static void channel(Context c) {
        c.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Phone+ health", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static String blocked(Context c) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return "Notification permission denied.";
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        if (!manager.areNotificationsEnabled() || channel != null
                && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return "Phone+ alerts blocked.";
        return "";
    }

    private static synchronized void notifyIssue(Context c, String issue) {
        SharedPreferences p = prefs(c);
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        if (!p.getBoolean("enabled", false)) return;
        if (issue.isEmpty()) {
            manager.cancel(JOB);
            p.edit().remove("alert").apply();
            return;
        }
        if (!blocked(c).isEmpty()) {
            if (p.contains("alert")) p.edit().remove("alert").apply();
            return;
        }
        if (issue.equals(p.getString("alert", ""))) return;
        try {
            channel(c);
            PendingIntent open = PendingIntent.getActivity(c, JOB, new Intent(c, PhonePlusActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            manager.notify(JOB, NotificationIcons.apply(new Notification.Builder(c, CHANNEL), false)
                    .setContentTitle("Phone+ needs attention").setContentText(issue)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                    .setContentIntent(open).setAutoCancel(true).build());
            p.edit().putString("alert", issue).apply();
        } catch (RuntimeException unavailable) {
            p.edit().putString("scheduled", "Could not post the alert. Review notification settings.").apply();
        }
    }
}
