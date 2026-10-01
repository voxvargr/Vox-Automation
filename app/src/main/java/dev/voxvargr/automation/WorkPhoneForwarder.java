package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Telephony;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.telephony.PhoneNumberUtils;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

final class WorkPhoneForwarder {
    private static final int MAX_TITLE_CHARS = 180;
    private static final int MAX_BODY_CHARS = 600;
    private static final int MAX_FORWARD_CHARS = 900;
    private static final int MAX_RECENT_EVENTS = 48;
    private static final int MAX_RECENT_CARRIER_SMS_BODY_HASHES = 16;
    private static final int MAX_IN_FLIGHT_BATCHES = 32;
    private static final long RECENT_EVENT_MAX_AGE_MS = 24L * 60L * 60L * 1000L;
    private static final long CARRIER_SMS_BODY_HASH_MAX_AGE_MS = 2L * 60L * 1000L;
    private static final Object SEND_STATE_LOCK = new Object();

    private static final String EVENT_MISSED_CALL = "missed call";
    private static final String EVENT_SMS = "SMS";
    private static final String EVENT_RCS = "RCS";
    private static final String EVENT_NOTIFICATION = "notification";
    private static final String EVENT_BATTERY = "battery";
    private static final String EVENT_TEST = "test";

    private WorkPhoneForwarder() {
    }

    static boolean commitSettingsImport(SharedPreferences.Editor editor) {
        if (editor == null) {
            return false;
        }
        synchronized (SEND_STATE_LOCK) {
            return editor.commit();
        }
    }

    static void onNotificationPosted(Context context, StatusBarNotification sbn) {
        onNotificationPosted(context, sbn, System.currentTimeMillis());
    }

    static void onNotificationPosted(
            Context context,
            StatusBarNotification sbn,
            long receivedAtMs
    ) {
        if (context == null || sbn == null || context.getPackageName().equals(sbn.getPackageName())) {
            return;
        }
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return;
        }

        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return;
        }

        // A categorized missed call belongs exclusively to the missed-call path. It must never
        // fall through to generic app notification forwarding, even when that source is disabled.
        if (Notification.CATEGORY_MISSED_CALL.equals(notification.category)) {
            if (!sourceEnabled(context, AutomationPrefs.WORK_FORWARD_MISSED_CALLS, true)) {
                return;
            }
            NotificationContent content = notificationContent(context, sbn);
            String detail = joinDetail(content.title, content.body);
            String message = detail.length() == 0
                    ? "[Work phone] Missed call."
                    : "[Work phone] Missed call: " + detail;
            sendAutomatic(
                    context,
                    EVENT_MISSED_CALL,
                    message,
                    "missed-call|" + safe(sbn.getPackageName()) + "|" + safe(sbn.getKey())
                            + "|" + sbn.getPostTime() + "|" + detail
            );
            return;
        }

        // Google Messages owns both carrier SMS and RCS notifications. Its CATEGORY_MESSAGE
        // notifications get a dedicated opt-in path before the generic allow-list/default-SMS
        // exclusion. Carrier SMS remains owned by SMS_RECEIVED and is best-effort de-duplicated
        // below with a short-lived salted body digest.
        if (WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE.equals(sbn.getPackageName())
                && Notification.CATEGORY_MESSAGE.equals(notification.category)) {
            String currentBody = currentIncomingGoogleMessageBody(notification);
            long currentMessageTime = currentGoogleMessageTime(
                    notification,
                    sbn.getPostTime()
            );
            boolean incoming = !sbn.isOngoing()
                    && (notification.flags & Notification.FLAG_ONGOING_EVENT) == 0
                    && currentBody.length() > 0;
            boolean rcsSourceEnabled = googleMessagesRcsEligibleNow(context);
            if (!WorkPhonePolicy.shouldForwardGoogleMessagesRcs(
                    sbn.getPackageName(),
                    true,
                    rcsSourceEnabled,
                    true,
                    true,
                    incoming
            )) {
                return;
            }
            NotificationContent baseContent = notificationContent(context, sbn);
            NotificationContent content = new NotificationContent(
                    baseContent.appLabel,
                    baseContent.title,
                    currentBody
            );
            if (matchesRecentCarrierSmsBody(context, currentBody, receivedAtMs)) {
                return;
            }
            String detail = joinDetail(content.title, content.body);
            String message = detail.length() == 0
                    ? "[Work phone] Google Messages RCS notification."
                    : "[Work phone] RCS: " + detail;
            sendAutomatic(
                    context,
                    EVENT_RCS,
                    message,
                    "rcs|" + safe(sbn.getPackageName()) + "|" + safe(sbn.getKey())
                            + "|" + currentMessageTime + "|" + detail,
                    receivedAtMs
            );
            return;
        }

        if (sbn.isOngoing()
                || (notification.flags & Notification.FLAG_ONGOING_EVENT) != 0) {
            return;
        }
        if (!sourceEnabled(context, AutomationPrefs.WORK_FORWARD_NOTIFICATIONS, false)) {
            return;
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        Set<String> storedAllowed = prefs.getStringSet(
                AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES,
                Collections.emptySet()
        );
        Set<String> allowed = storedAllowed == null
                ? Collections.emptySet()
                : new HashSet<>(storedAllowed);
        if (!WorkPhonePolicy.notificationPackageAllowed(allowed, sbn.getPackageName())) {
            return;
        }
        // Direct carrier-SMS forwarding owns the default Messages app. Excluding it here avoids
        // duplicate text alerts and prevents two similarly configured phones from echoing the
        // forwarded carrier message back to each other.
        if (sbn.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(context))) {
            return;
        }

        NotificationContent content = notificationContent(context, sbn);
        String detail = joinDetail(content.title, content.body);
        String message = "[Work phone] " + content.appLabel
                + (detail.length() == 0 ? " notification." : ": " + detail);
        sendAutomatic(
                context,
                EVENT_NOTIFICATION,
                message,
                "notification|" + safe(sbn.getPackageName()) + "|" + safe(sbn.getKey())
                        + "|" + sbn.getPostTime() + "|" + detail
        );
    }

    static void onIncomingSms(Context context, Intent intent) {
        onIncomingSms(context, intent, System.currentTimeMillis());
    }

    static void onIncomingSms(Context context, Intent intent, long receivedAtMs) {
        if (context == null || intent == null
                || !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) {
            return;
        }
        boolean carrierSmsEnabled = sourceEnabled(
                context,
                AutomationPrefs.WORK_FORWARD_SMS,
                true
        );
        boolean googleMessagesRcsEnabled = sourceEnabled(
                context,
                AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                false
        );
        if (!carrierSmsEnabled && !googleMessagesRcsEnabled) {
            return;
        }
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0) {
            setStatus(context, "Incoming SMS could not be read.", false);
            return;
        }

        String sender = "Unknown sender";
        StringBuilder body = new StringBuilder();
        long timestamp = Long.MAX_VALUE;
        for (SmsMessage part : parts) {
            if (part == null) {
                continue;
            }
            if ("Unknown sender".equals(sender)) {
                String candidate = part.getDisplayOriginatingAddress();
                if (candidate != null && candidate.trim().length() > 0) {
                    sender = candidate;
                }
            }
            String partBody = part.getDisplayMessageBody();
            if (partBody != null) {
                body.append(partBody);
            }
            timestamp = Math.min(timestamp, part.getTimestampMillis());
        }

        String safeBody = sanitize(body, MAX_BODY_CHARS);
        if (googleMessagesRcsEnabled) {
            recordCarrierSmsBodyHash(
                    context,
                    safeBody,
                    safeEventTime(receivedAtMs, System.currentTimeMillis())
            );
        }
        if (!carrierSmsEnabled) {
            return;
        }
        String destination = destination(context);
        if (samePhoneNumber(sender, destination)) {
            setStatus(context, "Incoming SMS from the forwarding destination was ignored.", false);
            return;
        }
        String safeSender = sanitize(sender, MAX_TITLE_CHARS);
        String detail = joinDetail(safeSender, safeBody);
        String message = detail.length() == 0
                ? "[Work phone] Incoming SMS."
                : "[Work phone] SMS from " + detail;
        sendAutomatic(
                context,
                EVENT_SMS,
                message,
                "sms|" + safeSender + "|" + timestamp + "|" + safeBody,
                receivedAtMs
        );
    }

    static void checkBattery(Context context) {
        if (context == null) {
            return;
        }
        Intent battery;
        try {
            battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (RuntimeException e) {
            setStatus(context, "Battery level could not be checked.", false);
            return;
        }
        if (battery == null) {
            return;
        }
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) {
            return;
        }
        checkBattery(context, Math.round(level * 100f / scale));
    }

    static void checkBattery(Context context, int percent) {
        if (context == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (SEND_STATE_LOCK) {
            SharedPreferences prefs = AutomationPrefs.get(context);
            List<WorkPhoneSmsBatch> batches = activeBatchesLocked(context, prefs, now);
            if (!sourceEnabled(context, AutomationPrefs.WORK_FORWARD_BATTERY, true)
                    || percent < 0
                    || percent > 100) {
                return;
            }
            int threshold = Math.max(1, Math.min(100, prefs.getInt(
                    AutomationPrefs.WORK_FORWARD_BATTERY_THRESHOLD,
                    WorkPhonePolicy.DEFAULT_BATTERY_THRESHOLD
            )));
            if (percent >= threshold) {
                if (prefs.getInt(
                        AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT,
                        -1
                ) >= 0 || prefs.getLong(
                        AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_MS,
                        0L
                ) != 0L) {
                    prefs.edit()
                            .putInt(AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT, -1)
                            .putLong(AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_MS, 0L)
                            .apply();
                }
                return;
            }

            boolean presenceKnown = presenceKnown(prefs);
            boolean atWork = presenceKnown && PlaceStore.insideAny(context, Place.KIND_WORK);
            int lastPercent = prefs.getInt(
                    AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT,
                    -1
            );
            long lastMs = prefs.getLong(
                    AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_MS,
                    0L
            );
            if (!WorkPhonePolicy.shouldSendBatteryAlert(
                    percent,
                    threshold,
                    lastPercent,
                    now,
                    lastMs,
                    presenceKnown,
                    atWork
            )) {
                if (!presenceKnown) {
                    setStatus(context,
                            "Battery alert paused until Work presence is known.", false);
                } else if (atWork) {
                    setStatus(context, "Battery alert suppressed at Work.", false);
                }
                return;
            }
            if (excludedByRule(context, prefs, now, presenceKnown, atWork)) {
                setStatus(context, "Battery alert skipped by the forwarding rule.", false);
                return;
            }
            for (WorkPhoneSmsBatch batch : batches) {
                if (batch.isBattery()) {
                    return;
                }
            }
            sendSmsLocked(
                    context,
                    "[Work phone] Battery " + percent + "%.",
                    EVENT_BATTERY,
                    "",
                    percent,
                    batches,
                    now
            );
        }
    }

    static void onPresenceChanged(Context context) {
        checkBattery(context);
    }

    static void onPresenceChanged(Context context, int currentBatteryPercent) {
        if (currentBatteryPercent >= 0) {
            checkBattery(context, currentBatteryPercent);
        } else {
            checkBattery(context);
        }
    }

    static SendResult sendTest(Context context) {
        if (context == null) {
            return SendResult.failure("Test message could not be queued.");
        }
        // A test deliberately bypasses the exclusion rule, but not the master safety gate,
        // destination validation, or Android's runtime SEND_SMS permission.
        return sendSms(
                context,
                "[Work phone] Vox Automation forwarding test.",
                EVENT_TEST,
                "",
                -1
        );
    }

    private static void sendAutomatic(
            Context context,
            String eventLabel,
            String message,
            String fingerprint
    ) {
        sendAutomatic(
                context,
                eventLabel,
                message,
                fingerprint,
                System.currentTimeMillis()
        );
    }

    private static void sendAutomatic(
            Context context,
            String eventLabel,
            String message,
            String fingerprint,
            long receivedAtMs
    ) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        boolean presenceKnown = presenceKnown(prefs);
        boolean atWork = presenceKnown && PlaceStore.insideAny(context, Place.KIND_WORK);
        long now = System.currentTimeMillis();
        long safeReceivedAt = safeEventTime(receivedAtMs, now);
        if (excludedByRule(context, prefs, safeReceivedAt, presenceKnown, atWork)
                || (safeReceivedAt != now
                && excludedByRule(context, prefs, now, presenceKnown, atWork))) {
            setStatus(context, capitalize(eventLabel) + " alert skipped by the forwarding rule.", false);
            return;
        }

        String hash = eventHash(fingerprint);
        synchronized (SEND_STATE_LOCK) {
            List<RecentEvent> recent = recentEvents(prefs, now);
            for (RecentEvent event : recent) {
                if (event.hash.equals(hash)) {
                    return;
                }
            }
            List<WorkPhoneSmsBatch> batches = activeBatchesLocked(context, prefs, now);
            for (WorkPhoneSmsBatch batch : batches) {
                if (hash.equals(batch.eventHash)) {
                    return;
                }
            }
            sendSmsLocked(context, message, eventLabel, hash, -1, batches, now);
        }
    }

    private static SendResult sendSms(
            Context context,
            String message,
            String eventLabel,
            String eventHash,
            int batteryPercent
    ) {
        synchronized (SEND_STATE_LOCK) {
            SharedPreferences prefs = AutomationPrefs.get(context);
            long now = System.currentTimeMillis();
            List<WorkPhoneSmsBatch> batches = activeBatchesLocked(context, prefs, now);
            return sendSmsLocked(
                    context,
                    message,
                    eventLabel,
                    eventHash,
                    batteryPercent,
                    batches,
                    now
            );
        }
    }

    private static SendResult sendSmsLocked(
            Context context,
            String message,
            String eventLabel,
            String eventHash,
            int batteryPercent,
            List<WorkPhoneSmsBatch> batches,
            long now
    ) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (!prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)) {
            return failure(context, "Work Phone forwarding is disabled.", false);
        }
        String destination = destination(context);
        if (!validDestination(destination)) {
            return failure(context, "A valid forwarding number is required.", false);
        }
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS)
                != PackageManager.PERMISSION_GRANTED) {
            return failure(context, "Send SMS permission is required.", false);
        }
        if (!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)) {
            return failure(context, "This device cannot send carrier SMS messages.", true);
        }

        String safeMessage = sanitize(message, MAX_FORWARD_CHARS);
        if (safeMessage.length() == 0) {
            return failure(context, "Forwarding message was empty.", false);
        }
        if (batches.size() >= MAX_IN_FLIGHT_BATCHES) {
            return failure(
                    context,
                    "Too many SMS alerts are awaiting confirmation.",
                    true
            );
        }

        SmsManager manager;
        ArrayList<String> parts;
        try {
            manager = SmsManager.getDefault();
            parts = manager.divideMessage(safeMessage);
        } catch (SecurityException e) {
            return failure(context, "Send SMS permission was rejected.", true);
        } catch (IllegalArgumentException | UnsupportedOperationException | IllegalStateException e) {
            return failure(context, capitalize(eventLabel) + " alert could not be queued.", true);
        } catch (RuntimeException e) {
            return failure(context, capitalize(eventLabel) + " alert could not be queued.", true);
        }
        if (parts == null || parts.isEmpty() || parts.size() > WorkPhoneSmsBatch.MAX_PARTS) {
            return failure(context, capitalize(eventLabel) + " alert could not be queued.", true);
        }

        WorkPhoneSmsBatch batch;
        try {
            batch = WorkPhoneSmsBatch.create(
                    UUID.randomUUID().toString(),
                    now,
                    WorkPhoneSmsBatch.kindForEventLabel(eventLabel),
                    parts.size(),
                    eventHash,
                    batteryPercent
            );
        } catch (IllegalArgumentException e) {
            return failure(context, capitalize(eventLabel) + " alert could not be queued.", true);
        }

        String queuedStatus = capitalize(eventLabel) + " alert queued.";
        batches.add(batch);
        if (!prefs.edit()
                .putString(
                        AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                        encodeBatches(batches)
                )
                .putString(
                        AutomationPrefs.WORK_FORWARD_LAST_STATUS,
                        sanitize(queuedStatus, 240)
                )
                .commit()) {
            batches.remove(batch);
            prefs.edit()
                    .putString(
                            AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                            encodeBatches(batches)
                    )
                    .commit();
            return failure(context, capitalize(eventLabel) + " alert state could not be saved.", true);
        }
        AutomationPrefs.log(context, "Work Phone: " + queuedStatus);

        ArrayList<PendingIntent> sentIntents = new ArrayList<>(parts.size());
        try {
            for (int partIndex = 0; partIndex < parts.size(); partIndex++) {
                sentIntents.add(sentResultIntent(context, batch, partIndex));
            }
            manager.sendMultipartTextMessage(destination, null, parts, sentIntents, null);
            return SendResult.success(queuedStatus);
        } catch (SecurityException e) {
            cancelPendingIntents(sentIntents);
            return failQueuedBatchLocked(
                    context,
                    prefs,
                    batches,
                    batch,
                    "Send SMS permission was rejected."
            );
        } catch (IllegalArgumentException | UnsupportedOperationException | IllegalStateException e) {
            cancelPendingIntents(sentIntents);
            return failQueuedBatchLocked(
                    context,
                    prefs,
                    batches,
                    batch,
                    capitalize(eventLabel) + " alert could not be queued."
            );
        } catch (RuntimeException e) {
            cancelPendingIntents(sentIntents);
            return failQueuedBatchLocked(
                    context,
                    prefs,
                    batches,
                    batch,
                    capitalize(eventLabel) + " alert could not be queued."
            );
        }
    }

    static void onSmsPartSent(
            Context context,
            String batchId,
            int partIndex,
            int resultCode
    ) {
        if (context == null || batchId == null || batchId.length() == 0) {
            return;
        }
        synchronized (SEND_STATE_LOCK) {
            SharedPreferences prefs = AutomationPrefs.get(context);
            long now = System.currentTimeMillis();
            List<WorkPhoneSmsBatch> batches = activeBatchesLocked(context, prefs, now);
            WorkPhoneSmsBatch batch = null;
            for (WorkPhoneSmsBatch candidate : batches) {
                if (batchId.equals(candidate.id)) {
                    batch = candidate;
                    break;
                }
            }
            if (batch == null) {
                return;
            }

            if (resultCode != Activity.RESULT_OK
                    || partIndex < 0
                    || partIndex >= batch.partCount) {
                failQueuedBatchLocked(
                        context,
                        prefs,
                        batches,
                        batch,
                        capitalize(batch.eventLabel()) + " alert failed to send."
                );
                return;
            }
            if (!batch.markPartSucceeded(partIndex)) {
                // A duplicated callback is harmless; each PendingIntent is also one-shot.
                return;
            }
            if (!batch.isComplete()) {
                if (!prefs.edit()
                        .putString(
                                AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                                encodeBatches(batches)
                        )
                        .commit()) {
                    failQueuedBatchLocked(
                            context,
                            prefs,
                            batches,
                            batch,
                            capitalize(batch.eventLabel())
                                    + " alert confirmation could not be saved."
                    );
                }
                return;
            }

            batches.remove(batch);
            String sentStatus = capitalize(batch.eventLabel()) + " alert sent.";
            SharedPreferences.Editor editor = prefs.edit()
                    .putString(
                            AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                            encodeBatches(batches)
                    )
                    .putString(
                            AutomationPrefs.WORK_FORWARD_LAST_STATUS,
                            sanitize(sentStatus, 240)
                    );
            if (batch.isAutomatic()) {
                List<RecentEvent> recent = recentEvents(prefs, now);
                boolean alreadyRecorded = false;
                for (RecentEvent event : recent) {
                    if (event.hash.equals(batch.eventHash)) {
                        alreadyRecorded = true;
                        break;
                    }
                }
                if (!alreadyRecorded) {
                    recent.add(new RecentEvent(batch.eventHash, now));
                    while (recent.size() > MAX_RECENT_EVENTS) {
                        recent.remove(0);
                    }
                }
                editor.putString(
                        AutomationPrefs.WORK_FORWARD_RECENT_EVENT_HASHES,
                        encodeRecentEvents(recent)
                );
            } else if (batch.isBattery()) {
                editor.putInt(
                                AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_PERCENT,
                                batch.batteryPercent
                        )
                        .putLong(AutomationPrefs.WORK_FORWARD_LAST_BATTERY_ALERT_MS, now);
            }
            if (!editor.commit()) {
                setStatus(
                        context,
                        capitalize(batch.eventLabel()) + " alert result could not be saved.",
                        true
                );
                return;
            }
            AutomationPrefs.log(context, "Work Phone: " + sentStatus);
        }
    }

    private static String currentIncomingGoogleMessageBody(Notification notification) {
        Bundle extras = notification.extras == null ? Bundle.EMPTY : notification.extras;
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            for (int index = messages.length - 1; index >= 0; index--) {
                if (!(messages[index] instanceof Bundle)) {
                    continue;
                }
                Bundle message = (Bundle) messages[index];
                String text = sanitize(message.getCharSequence("text"), MAX_BODY_CHARS);
                if (text.length() == 0) {
                    // The newest item may be an image, sticker, or redacted preview. Falling
                    // through to older history would re-forward a previous text as if it were new.
                    return "";
                }
                CharSequence sender = message.getCharSequence("sender");
                Parcelable senderPerson = message.getParcelable("sender_person");
                if ((sender == null || sender.length() == 0) && senderPerson == null) {
                    // MessagingStyle represents a message authored by the local user without
                    // an external sender. Do not turn inline-reply/self updates into RCS alerts.
                    return "";
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        && senderPerson instanceof Person) {
                    Parcelable selfPerson = extras.getParcelable(
                            Notification.EXTRA_MESSAGING_PERSON
                    );
                    if (selfPerson instanceof Person
                            && samePerson((Person) senderPerson, (Person) selfPerson)) {
                        return "";
                    }
                }
                CharSequence self = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME);
                boolean externalSender = sender == null
                        || self == null
                        || !sender.toString().contentEquals(self);
                return externalSender ? text : "";
            }
            return "";
        }

        // Some Google Messages builds use a standard title/text notification instead of
        // MessagingStyle. A remote-input history means this update was caused by a local reply.
        CharSequence[] remoteHistory = extras.getCharSequenceArray(
                Notification.EXTRA_REMOTE_INPUT_HISTORY
        );
        if ((remoteHistory != null && remoteHistory.length > 0)
                || sanitize(extras.getCharSequence(Notification.EXTRA_TITLE), MAX_TITLE_CHARS)
                .length() == 0) {
            return "";
        }
        String text = sanitize(extras.getCharSequence(Notification.EXTRA_TEXT), MAX_BODY_CHARS);
        if (text.length() > 0) {
            return text;
        }
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0) {
            return sanitize(lines[lines.length - 1], MAX_BODY_CHARS);
        }
        return "";
    }

    private static long currentGoogleMessageTime(Notification notification, long fallback) {
        Bundle extras = notification.extras == null ? Bundle.EMPTY : notification.extras;
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null) {
            for (int index = messages.length - 1; index >= 0; index--) {
                if (!(messages[index] instanceof Bundle)) {
                    continue;
                }
                Bundle message = (Bundle) messages[index];
                if (sanitize(message.getCharSequence("text"), MAX_BODY_CHARS).length() == 0) {
                    continue;
                }
                long messageTime = message.getLong("time", 0L);
                if (messageTime > 0L) {
                    return messageTime;
                }
                break;
            }
        }
        if (notification.when > 0L) {
            return notification.when;
        }
        return fallback;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.P)
    private static boolean samePerson(Person first, Person second) {
        String firstKey = first.getKey();
        String secondKey = second.getKey();
        if (firstKey != null && firstKey.length() > 0
                && secondKey != null && secondKey.length() > 0) {
            return firstKey.equals(secondKey);
        }
        String firstUri = first.getUri();
        String secondUri = second.getUri();
        if (firstUri != null && firstUri.length() > 0
                && secondUri != null && secondUri.length() > 0) {
            return firstUri.equals(secondUri);
        }
        CharSequence firstName = first.getName();
        CharSequence secondName = second.getName();
        return firstName != null
                && secondName != null
                && firstName.toString().contentEquals(secondName);
    }

    private static PendingIntent sentResultIntent(
            Context context,
            WorkPhoneSmsBatch batch,
            int partIndex
    ) {
        Uri data = new Uri.Builder()
                .scheme("voxautomation")
                .authority("sms-sent")
                .appendPath(batch.id)
                .appendPath(String.valueOf(partIndex))
                .build();
        Intent result = new Intent(context, SmsSentReceiver.class)
                .setAction(SmsSentReceiver.ACTION_SMS_SENT)
                .setData(data)
                .setPackage(context.getPackageName())
                .putExtra(SmsSentReceiver.EXTRA_BATCH_ID, batch.id)
                .putExtra(SmsSentReceiver.EXTRA_PART_INDEX, partIndex);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_ONE_SHOT
                | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(
                context,
                31 * batch.id.hashCode() + partIndex,
                result,
                flags
        );
    }

    private static void cancelPendingIntents(List<PendingIntent> pendingIntents) {
        for (PendingIntent pendingIntent : pendingIntents) {
            if (pendingIntent != null) {
                pendingIntent.cancel();
            }
        }
    }

    private static SendResult failQueuedBatchLocked(
            Context context,
            SharedPreferences prefs,
            List<WorkPhoneSmsBatch> batches,
            WorkPhoneSmsBatch batch,
            String status
    ) {
        batches.remove(batch);
        String safeStatus = sanitize(status, 240);
        prefs.edit()
                .putString(
                        AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                        encodeBatches(batches)
                )
                .putString(AutomationPrefs.WORK_FORWARD_LAST_STATUS, safeStatus)
                .commit();
        AutomationPrefs.log(context, "Work Phone: " + safeStatus);
        return SendResult.failure(safeStatus);
    }

    private static void pruneStaleBatches(Context context, long now) {
        synchronized (SEND_STATE_LOCK) {
            activeBatchesLocked(context, AutomationPrefs.get(context), now);
        }
    }

    private static List<WorkPhoneSmsBatch> activeBatchesLocked(
            Context context,
            SharedPreferences prefs,
            long now
    ) {
        String raw = prefs.getString(
                AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                ""
        );
        ArrayList<WorkPhoneSmsBatch> batches = new ArrayList<>();
        boolean discarded = false;
        if (raw != null && raw.length() > 0) {
            for (String line : raw.split("\\n")) {
                WorkPhoneSmsBatch batch = WorkPhoneSmsBatch.parse(line);
                if (batch == null
                        || !batch.isFresh(now)
                        || batches.size() >= MAX_IN_FLIGHT_BATCHES) {
                    discarded = true;
                    continue;
                }
                batches.add(batch);
            }
        }
        if (discarded) {
            String status = "SMS alert confirmation expired or was invalid.";
            prefs.edit()
                    .putString(
                            AutomationPrefs.WORK_FORWARD_IN_FLIGHT_SMS_BATCHES,
                            encodeBatches(batches)
                    )
                    .putString(AutomationPrefs.WORK_FORWARD_LAST_STATUS, status)
                    .commit();
            AutomationPrefs.log(context, "Work Phone: " + status);
        }
        return batches;
    }

    private static String encodeBatches(List<WorkPhoneSmsBatch> batches) {
        StringBuilder raw = new StringBuilder();
        for (WorkPhoneSmsBatch batch : batches) {
            if (raw.length() > 0) {
                raw.append('\n');
            }
            raw.append(batch.encode());
        }
        return raw.toString();
    }

    private static boolean sourceEnabled(Context context, String key, boolean defaultValue) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        return prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)
                && prefs.getBoolean(key, defaultValue);
    }

    static boolean shouldQueueGoogleMessagesNotification(Context context, long receivedAtMs) {
        if (!googleMessagesRcsEligibleNow(context)) {
            return false;
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        boolean known = presenceKnown(prefs);
        boolean atWork = known && PlaceStore.insideAny(context, Place.KIND_WORK);
        long now = System.currentTimeMillis();
        return !excludedByRule(
                context,
                prefs,
                safeEventTime(receivedAtMs, now),
                known,
                atWork
        );
    }

    private static boolean googleMessagesRcsEligibleNow(Context context) {
        if (context == null
                || !sourceEnabled(
                        context,
                        AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                        false
                )
                || context.checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                != PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.SEND_SMS)
                != PackageManager.PERMISSION_GRANTED
                || !notificationListenerAccessGranted(context)
                || !googleMessagesInstalled(context)) {
            return false;
        }
        try {
            return WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE.equals(
                    Telephony.Sms.getDefaultSmsPackage(context)
            );
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean notificationListenerAccessGranted(Context context) {
        try {
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(),
                    "enabled_notification_listeners"
            );
            if (enabled == null || enabled.length() == 0) {
                return false;
            }
            for (String flattened : enabled.split(":")) {
                ComponentName component = ComponentName.unflattenFromString(flattened);
                if (component != null
                        && context.getPackageName().equals(component.getPackageName())) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static long safeEventTime(long eventTime, long now) {
        return eventTime > 0L && eventTime <= now + 60_000L ? eventTime : now;
    }

    private static boolean excludedByRule(
            Context context,
            SharedPreferences prefs,
            long now,
            boolean presenceKnown,
            boolean atWork
    ) {
        return WorkPhonePolicy.isExcludedNow(
                now,
                TimeZone.getDefault(),
                prefs.getBoolean(AutomationPrefs.WORK_FORWARD_RULE_ENABLED, false),
                prefs.getString(
                        AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE,
                        WorkPhonePolicy.DEFAULT_RULE_DAY_MODE
                ),
                prefs.getInt(
                        AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE,
                        WorkPhonePolicy.DEFAULT_RULE_START_MINUTE
                ),
                prefs.getInt(
                        AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE,
                        WorkPhonePolicy.DEFAULT_RULE_END_MINUTE
                ),
                prefs.getString(
                        AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE,
                        WorkPhonePolicy.DEFAULT_RULE_LOCATION_MODE
                ),
                presenceKnown,
                atWork
        );
    }

    private static boolean presenceKnown(SharedPreferences prefs) {
        if (!prefs.getBoolean(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, false)) {
            return false;
        }
        long updated = prefs.getLong(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS, 0L);
        return WorkPhonePolicy.isPresenceFresh(true, updated, System.currentTimeMillis());
    }

    private static NotificationContent notificationContent(
            Context context,
            StatusBarNotification sbn
    ) {
        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras == null ? Bundle.EMPTY : notification.extras;
        String title = sanitize(extras.getCharSequence(Notification.EXTRA_TITLE), MAX_TITLE_CHARS);
        String body = sanitize(extras.getCharSequence(Notification.EXTRA_BIG_TEXT), MAX_BODY_CHARS);
        if (body.length() == 0) {
            body = sanitize(extras.getCharSequence(Notification.EXTRA_TEXT), MAX_BODY_CHARS);
        }
        if (body.length() == 0) {
            body = notificationLines(extras);
        }
        if (body.length() == 0) {
            body = messagingStyleText(extras);
        }
        if (title.equals(body)) {
            body = "";
        }
        return new NotificationContent(appLabel(context, sbn.getPackageName()), title, body);
    }

    private static String notificationLines(Bundle extras) {
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines == null || lines.length == 0) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        for (CharSequence line : lines) {
            String safeLine = sanitize(line, MAX_BODY_CHARS);
            if (safeLine.length() == 0) {
                continue;
            }
            if (joined.length() > 0) {
                joined.append(" | ");
            }
            joined.append(safeLine);
            if (joined.length() >= MAX_BODY_CHARS) {
                break;
            }
        }
        return sanitize(joined, MAX_BODY_CHARS);
    }

    private static String messagingStyleText(Bundle extras) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return "";
        }
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages == null || messages.length == 0) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        int first = Math.max(0, messages.length - 3);
        for (int i = first; i < messages.length; i++) {
            if (!(messages[i] instanceof Bundle)) {
                continue;
            }
            Bundle message = (Bundle) messages[i];
            String text = sanitize(message.getCharSequence("text"), MAX_BODY_CHARS);
            if (text.length() == 0) {
                continue;
            }
            if (joined.length() > 0) {
                joined.append(" | ");
            }
            joined.append(text);
        }
        return sanitize(joined, MAX_BODY_CHARS);
    }

    @SuppressWarnings("deprecation")
    private static String appLabel(Context context, String packageName) {
        try {
            PackageManager manager = context.getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            return sanitize(manager.getApplicationLabel(info), MAX_TITLE_CHARS);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return sanitize(packageName, MAX_TITLE_CHARS);
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean googleMessagesInstalled(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                    0
            );
            return info.enabled;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private static void recordCarrierSmsBodyHash(Context context, String body, long now) {
        String normalized = sanitize(body, MAX_BODY_CHARS);
        if (normalized.length() == 0) {
            return;
        }
        synchronized (SEND_STATE_LOCK) {
            SharedPreferences prefs = AutomationPrefs.get(context);
            if (!prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)
                    || !prefs.getBoolean(
                            AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                            false
                    )) {
                return;
            }
            String hash = saltedCarrierSmsBodyHash(prefs, normalized);
            List<RecentEvent> recent = recentCarrierSmsBodyHashes(prefs, now);
            recent.add(new RecentEvent(hash, now));
            while (recent.size() > MAX_RECENT_CARRIER_SMS_BODY_HASHES) {
                recent.remove(0);
            }
            prefs.edit()
                    .putString(
                            AutomationPrefs.WORK_FORWARD_RECENT_CARRIER_SMS_BODY_HASHES,
                            encodeRecentEvents(recent)
                    )
                    .commit();
        }
    }

    private static boolean matchesRecentCarrierSmsBody(
            Context context,
            String currentBody,
            long notificationPostTime
    ) {
        String normalizedBody = sanitize(currentBody, MAX_BODY_CHARS);
        if (normalizedBody.length() == 0) {
            return false;
        }
        synchronized (SEND_STATE_LOCK) {
            SharedPreferences prefs = AutomationPrefs.get(context);
            if (!prefs.getBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)
                    || !prefs.getBoolean(
                            AutomationPrefs.WORK_FORWARD_GOOGLE_MESSAGES_RCS,
                            false
                    )) {
                return false;
            }
            long now = System.currentTimeMillis();
            List<RecentEvent> recent = recentCarrierSmsBodyHashes(prefs, now);
            prefs.edit()
                    .putString(
                            AutomationPrefs.WORK_FORWARD_RECENT_CARRIER_SMS_BODY_HASHES,
                            encodeRecentEvents(recent)
                    )
                    .apply();
            long referenceTime = notificationPostTime > 0L ? notificationPostTime : now;
            String hash = saltedCarrierSmsBodyHash(prefs, normalizedBody);
            for (RecentEvent event : recent) {
                if (event.hash.equals(hash)
                        && Math.abs(referenceTime - event.timestampMs)
                        <= CARRIER_SMS_BODY_HASH_MAX_AGE_MS) {
                    return true;
                }
            }
            return false;
        }
    }

    private static String saltedCarrierSmsBodyHash(
            SharedPreferences prefs,
            String normalizedBody
    ) {
        String salt = prefs.getString(AutomationPrefs.WORK_FORWARD_CARRIER_SMS_HASH_SALT, "");
        if (salt == null || salt.length() < 16 || salt.length() > 64) {
            salt = UUID.randomUUID().toString();
            prefs.edit()
                    .putString(AutomationPrefs.WORK_FORWARD_CARRIER_SMS_HASH_SALT, salt)
                    .commit();
        }
        return eventHash("carrier-sms-body|" + salt + "|" + normalizedBody);
    }

    private static String destination(Context context) {
        String raw = AutomationPrefs.get(context).getString(
                AutomationPrefs.WORK_FORWARD_DESTINATION,
                ""
        );
        if (raw == null) {
            return "";
        }
        return PhoneNumberUtils.stripSeparators(raw.trim());
    }

    private static boolean validDestination(String destination) {
        if (destination == null || !PhoneNumberUtils.isGlobalPhoneNumber(destination)) {
            return false;
        }
        int digitCount = 0;
        for (int i = 0; i < destination.length(); i++) {
            if (Character.isDigit(destination.charAt(i))) {
                digitCount++;
            }
        }
        return digitCount >= 7;
    }

    private static boolean samePhoneNumber(String first, String second) {
        if (first == null || second == null || first.length() == 0 || second.length() == 0) {
            return false;
        }
        try {
            return PhoneNumberUtils.compare(first, second);
        } catch (RuntimeException e) {
            return PhoneNumberUtils.normalizeNumber(first)
                    .equals(PhoneNumberUtils.normalizeNumber(second));
        }
    }

    private static String joinDetail(String first, String second) {
        String safeFirst = sanitize(first, MAX_TITLE_CHARS);
        String safeSecond = sanitize(second, MAX_BODY_CHARS);
        if (safeFirst.length() == 0) {
            return safeSecond;
        }
        if (safeSecond.length() == 0) {
            return safeFirst;
        }
        return safeFirst + " - " + safeSecond;
    }

    private static String sanitize(CharSequence value, int maxChars) {
        if (value == null || maxChars <= 0) {
            return "";
        }
        StringBuilder safe = new StringBuilder(Math.min(value.length(), maxChars));
        boolean previousWhitespace = false;
        boolean truncated = false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isWhitespace(character)) {
                if (safe.length() > 0 && !previousWhitespace) {
                    safe.append(' ');
                }
                previousWhitespace = true;
            } else if (!Character.isISOControl(character)) {
                safe.append(character);
                previousWhitespace = false;
            }
            if (safe.length() >= maxChars) {
                truncated = i + 1 < value.length();
                break;
            }
        }
        while (safe.length() > 0 && safe.charAt(safe.length() - 1) == ' ') {
            safe.deleteCharAt(safe.length() - 1);
        }
        if (safe.length() > 0 && Character.isHighSurrogate(safe.charAt(safe.length() - 1))) {
            safe.deleteCharAt(safe.length() - 1);
        }
        if (truncated && safe.length() > 3) {
            safe.setLength(Math.min(safe.length(), maxChars - 3));
            safe.append("...");
        }
        return safe.toString();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String capitalize(String value) {
        if (value == null || value.length() == 0) {
            return "Forwarding";
        }
        return value.substring(0, 1).toUpperCase(Locale.US) + value.substring(1);
    }

    private static String eventHash(String fingerprint) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(safe(fingerprint).getBytes(StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                hash.append(String.format(Locale.US, "%02x", bytes[i] & 0xff));
            }
            return hash.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(safe(fingerprint).hashCode());
        }
    }

    private static List<RecentEvent> recentEvents(SharedPreferences prefs, long now) {
        String raw = prefs.getString(AutomationPrefs.WORK_FORWARD_RECENT_EVENT_HASHES, "");
        return recentHashEvents(raw, now, RECENT_EVENT_MAX_AGE_MS, MAX_RECENT_EVENTS);
    }

    private static List<RecentEvent> recentCarrierSmsBodyHashes(
            SharedPreferences prefs,
            long now
    ) {
        String raw = prefs.getString(
                AutomationPrefs.WORK_FORWARD_RECENT_CARRIER_SMS_BODY_HASHES,
                ""
        );
        return recentHashEvents(
                raw,
                now,
                CARRIER_SMS_BODY_HASH_MAX_AGE_MS,
                MAX_RECENT_CARRIER_SMS_BODY_HASHES
        );
    }

    private static List<RecentEvent> recentHashEvents(
            String raw,
            long now,
            long maxAgeMs,
            int maxEvents
    ) {
        ArrayList<RecentEvent> recent = new ArrayList<>();
        if (raw == null || raw.length() == 0) {
            return recent;
        }
        long oldest = now - maxAgeMs;
        for (String line : raw.split("\\n")) {
            int separator = line.lastIndexOf(':');
            if (separator <= 0 || separator >= line.length() - 1) {
                continue;
            }
            try {
                long timestamp = Long.parseLong(line.substring(separator + 1));
                if (timestamp >= oldest && timestamp <= now + 60_000L) {
                    recent.add(new RecentEvent(line.substring(0, separator), timestamp));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        while (recent.size() > maxEvents) {
            recent.remove(0);
        }
        return recent;
    }

    private static String encodeRecentEvents(List<RecentEvent> recent) {
        StringBuilder raw = new StringBuilder();
        for (RecentEvent event : recent) {
            if (raw.length() > 0) {
                raw.append('\n');
            }
            raw.append(event.hash).append(':').append(event.timestampMs);
        }
        return raw.toString();
    }

    private static SendResult failure(
            Context context,
            String status,
            boolean writeLog
    ) {
        setStatus(context, status, writeLog);
        return SendResult.failure(status);
    }

    private static void setStatus(Context context, String status, boolean writeLog) {
        if (context == null) {
            return;
        }
        String safeStatus = sanitize(status, 240);
        AutomationPrefs.get(context).edit()
                .putString(AutomationPrefs.WORK_FORWARD_LAST_STATUS, safeStatus)
                .apply();
        if (writeLog) {
            AutomationPrefs.log(context, "Work Phone: " + safeStatus);
        }
    }

    static final class SendResult {
        final boolean success;
        final String message;

        private SendResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }

        static SendResult success(String message) {
            return new SendResult(true, message);
        }

        static SendResult failure(String message) {
            return new SendResult(false, message);
        }
    }

    private static final class NotificationContent {
        final String appLabel;
        final String title;
        final String body;

        NotificationContent(String appLabel, String title, String body) {
            this.appLabel = appLabel.length() == 0 ? "App" : appLabel;
            this.title = title;
            this.body = body;
        }
    }

    private static final class RecentEvent {
        final String hash;
        final long timestampMs;

        RecentEvent(String hash, long timestampMs) {
            this.hash = hash;
            this.timestampMs = timestampMs;
        }
    }
}
