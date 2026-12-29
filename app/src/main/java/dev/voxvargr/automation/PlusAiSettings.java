package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.json.*;

/** Nonportable local listener configuration and independently revocable consumer keys. */
final class PlusAiSettings {
    static final int PORT=8768;
    static final String BASE="https://127.0.0.1:"+PORT+"/v1";
    private final Context context;
    PlusAiSettings(Context context){this.context=context.getApplicationContext();}
    SharedPreferences prefs(){return context.getSharedPreferences("plus-ai",0);}
    String model(){return prefs().getString("model","");}
    String backend(){return prefs().getString("backend","cpu");}
    synchronized String newKey(String label)throws Exception{
        if(label==null || label.isBlank() || label.length()>60)throw new IllegalArgumentException("Enter a short client label.");
        JSONObject keys=keys();if(keys.length()>=16 && !keys.has(label))throw new IllegalStateException("Remove an old client first (16 maximum).");
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);String value=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);Arrays.fill(bytes,(byte)0);
        keys.put(label,hash(value));new SecureVault(context).write("plus-ai-clients",keys.toString().getBytes(StandardCharsets.UTF_8));return value;
    }
    synchronized void revokeAll(){new SecureVault(context).delete("plus-ai-clients");}
    synchronized boolean authorized(String header)throws Exception{
        if(header==null || !header.startsWith("Bearer ") || header.length()>160)return false;
        byte[] digest=hash(header.substring(7)).getBytes(StandardCharsets.US_ASCII);boolean match=false;JSONObject keys=keys();
        for(Iterator<String> it=keys.keys();it.hasNext();)match|=MessageDigest.isEqual(digest,keys.getString(it.next()).getBytes(StandardCharsets.US_ASCII));
        return match;
    }
    private JSONObject keys()throws Exception{byte[] bytes=new SecureVault(context).read("plus-ai-clients");return bytes==null?new JSONObject():new JSONObject(new String(bytes,StandardCharsets.UTF_8));}
    private static String hash(String key)throws Exception{return PlusAiAndroidBackend.hex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));}
}
