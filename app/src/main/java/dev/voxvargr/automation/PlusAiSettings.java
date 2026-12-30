package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.json.*;

/** Nonportable local listener configuration and independently revocable consumer keys. */
final class PlusAiSettings implements PlusAiServer.Configuration {
    static final int PORT=8768;
    enum Transport {
        HTTP, HTTPS;
        static Transport resolve(String saved,boolean configured){
            if(saved==null)return configured?HTTPS:HTTP;
            return HTTP.name().equals(saved)?HTTP:HTTPS;
        }
        String base(){return name().toLowerCase(Locale.ROOT)+"://127.0.0.1:"+PORT+"/v1";}
        PlusAiServer listen(Context context,PlusAiServer.Configuration config,PlusAiEngine engine)throws Exception{
            if(this==HTTP)return PlusAiServer.http(PORT,config,engine);
            return PlusAiServer.https(new PlusAiTls(context).serverContext(),PORT,config,engine);
        }
    }
    private final Context context;
    PlusAiSettings(Context context){this.context=context.getApplicationContext();}
    SharedPreferences prefs(){return context.getSharedPreferences("plus-ai",0);}
    @Override public String model(){return prefs().getString("model","");}
    @Override public String backend(){return prefs().getString("backend","cpu");}
    Transport transport(){
        String saved=prefs().getString("transport",null);
        // Alpha2 had only HTTPS. Preserve configured installations, even with an incomplete identity.
        return Transport.resolve(saved,saved==null && (prefs().contains("model") || PlusAiTls.hasIdentityDirectory(context)));
    }
    void selectModel(String id){
        // Save the current mode with the first selection so it won't look like an alpha2 upgrade.
        prefs().edit().putString("transport",transport().name()).putString("model",id).apply();
    }
    void selectTransport(Transport mode){prefs().edit().putString("transport",mode.name()).apply();}
    synchronized String newKey(String label)throws Exception{
        if(label==null || label.isBlank() || label.length()>60)throw new IllegalArgumentException("Enter a short client label.");
        JSONObject keys=keys();if(keys.length()>=16 && !keys.has(label))throw new IllegalStateException("Remove an old client first (16 maximum).");
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);String value=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);Arrays.fill(bytes,(byte)0);
        keys.put(label,hash(value));new SecureVault(context).write("plus-ai-clients",keys.toString().getBytes(StandardCharsets.UTF_8));return value;
    }
    synchronized void revokeAll(){new SecureVault(context).delete("plus-ai-clients");}
    @Override public synchronized boolean authorized(String header)throws Exception{
        if(header==null || !header.startsWith("Bearer ") || header.length()>160)return false;
        byte[] digest=hash(header.substring(7)).getBytes(StandardCharsets.US_ASCII);boolean match=false;JSONObject keys=keys();
        for(Iterator<String> it=keys.keys();it.hasNext();)match|=MessageDigest.isEqual(digest,keys.getString(it.next()).getBytes(StandardCharsets.US_ASCII));
        return match;
    }
    private JSONObject keys()throws Exception{byte[] bytes=new SecureVault(context).read("plus-ai-clients");return bytes==null?new JSONObject():new JSONObject(new String(bytes,StandardCharsets.UTF_8));}
    private static String hash(String key)throws Exception{return PlusAiAndroidBackend.hex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));}
}
