package dev.voxvargr.automation;

import android.app.Notification;
import android.app.Person;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/** Bounded primitive notification data only; never serializes framework notification objects. */
final class ForwardCapture {
    static final int MAX_MESSAGES = 32;
    private ForwardCapture() { }

    static JSONObject snapshot(Context context, StatusBarNotification sbn) throws Exception {
        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras == null ? Bundle.EMPTY : notification.extras;
        String label = sbn.getPackageName();
        try {
            label = context.getPackageManager().getApplicationLabel(context.getPackageManager()
                    .getApplicationInfo(sbn.getPackageName(), 0)).toString();
        } catch (Exception ignored) { }
        JSONArray lines = new JSONArray();
        CharSequence[] textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (textLines != null) {
            for (int index = 0; index < Math.min(16, textLines.length); index++) {
                lines.put(text(textLines[index], 512));
            }
        }
        JSONArray messages = new JSONArray();
        Parcelable[] entries = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        Map<String, Integer> duplicates = new HashMap<>();
        if (entries != null) {
            int first = Math.max(0, entries.length - MAX_MESSAGES);
            for (int index = first; index < entries.length; index++) {
                if (!(entries[index] instanceof Bundle)) continue;
                Bundle entry = (Bundle) entries[index];
                String sender = text(entry.getCharSequence("sender"), 180);
                String personKey = sender;
                if (Build.VERSION.SDK_INT >= 28) {
                    Object personObject = entry.getParcelable("sender_person");
                    if (personObject instanceof Person) {
                        Person person = (Person) personObject;
                        sender = text(person.getName(), 180);
                        personKey = person.getKey() != null ? person.getKey() : sender;
                    }
                }
                String body = text(entry.getCharSequence("text"), 2048);
                if (body.isEmpty()) continue;
                long timestamp = entry.getLong("time", 0L);
                String identity = hash(personKey + "\u0000" + timestamp + "\u0000" + body);
                int occurrence = duplicates.containsKey(identity) ? duplicates.get(identity) : 0;
                duplicates.put(identity, occurrence + 1);
                messages.put(new JSONObject().put("messageId", identity + ":" + occurrence)
                        .put("sender", sender).put("text", body).put("timeMs", timestamp));
            }
        }
        JSONObject result = new JSONObject()
                .put("package", sbn.getPackageName()).put("appLabel", text(label, 180))
                .put("title", text(extras.getCharSequence(Notification.EXTRA_TITLE), 256))
                .put("text", text(extras.getCharSequence(Notification.EXTRA_TEXT), 4096))
                .put("expandedText", text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT), 4096))
                .put("lines", lines).put("messages", messages)
                .put("category", notification.category == null ? "" : notification.category)
                .put("sourcePostMs", sbn.getPostTime())
                .put("sourceWhenMs", notification.when)
                .put("group", hash(sbn.getGroupKey() == null ? "" : sbn.getGroupKey()))
                .put("summary", (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0)
                .put("ongoing", sbn.isOngoing())
                .put("truncated", entries != null && entries.length > MAX_MESSAGES
                        || textLines != null && textLines.length > 16
                        || length(extras.getCharSequence(Notification.EXTRA_TITLE)) > 256
                        || length(extras.getCharSequence(Notification.EXTRA_TEXT)) > 4096
                        || length(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)) > 4096)
                .put("contentUnavailable", messages.length() == 0
                        && text(extras.getCharSequence(Notification.EXTRA_TEXT), 1).isEmpty()
                        && text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT), 1).isEmpty());
        while (result.toString().getBytes(StandardCharsets.UTF_8).length > 48 * 1024
                && result.getJSONArray("messages").length() > 1) {
            JSONArray current = result.getJSONArray("messages");
            JSONArray bounded = new JSONArray();
            for (int index = current.length() / 2; index < current.length(); index++) bounded.put(current.get(index));
            result.put("messages", bounded).put("truncated", true);
        }
        return result;
    }

    private static int length(CharSequence value) { return value == null ? 0 : value.length(); }

    static String fingerprint(JSONObject snapshot) throws Exception {
        JSONObject meaningful = new JSONObject(snapshot.toString());
        meaningful.remove("sourcePostMs");
        meaningful.remove("sourceWhenMs");
        meaningful.remove("group");
        return hash(meaningful.toString());
    }

    static String searchText(JSONObject snapshot) {
        StringBuilder text=new StringBuilder();
        text.append(snapshot.optString("title")).append('\n').append(snapshot.optString("text"))
                .append('\n').append(snapshot.optString("expandedText"));
        JSONArray lines=snapshot.optJSONArray("lines");
        if(lines!=null)for(int index=0;index<lines.length();index++)text.append('\n').append(lines.optString(index));
        JSONArray messages=snapshot.optJSONArray("messages");
        if(messages!=null)for(int index=0;index<messages.length();index++) {
            JSONObject entry=messages.optJSONObject(index);
            if(entry!=null)text.append('\n').append(entry.optString("sender")).append('\n').append(entry.optString("text"));
        }
        return text.toString();
    }

    static String text(CharSequence value, int maximum) {
        if (value == null) return "";
        StringBuilder output = new StringBuilder();
        for (int index = 0; index < value.length() && output.length() < maximum; index++) {
            char character = value.charAt(index);
            if (character == '\n' || character == '\t' || character >= 32 && character != 127) {
                output.append(character);
            }
        }
        return output.toString().trim();
    }

    static String hash(String input) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte value : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
