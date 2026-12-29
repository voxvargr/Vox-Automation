package dev.voxvargr.automation;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import app.plusos.ai.IAiService;
import app.plusos.ai.IAiCallback;
import org.json.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.concurrent.*;

/** Original-publisher, permission-checked +PLUS service. Never calls its global cancel() API. */
final class PlusAiAndroidBackend implements PlusAiEngine.Backend {
    static final String PACKAGE="app.plusos.ai", PERMISSION="app.plusos.ai.permission.USE_AI";
    static final String SIGNER="9c28849a98597993a2d8b5db301e73f12d7ca2794f969d0247d52e181de9edaf";
    private final Context context;
    private IAiService service;
    private ServiceConnection connection;
    private volatile boolean uncertain;
    PlusAiAndroidBackend(Context context){this.context=context.getApplicationContext();}
    static PackageInfo trusted(Context context)throws Exception{
        if(Build.VERSION.SDK_INT<34)throw new IOException("+PLUS AI requires Android 14 or newer. Other Vox features remain available.");
        PackageInfo info=context.getPackageManager().getPackageInfo(PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES);
        boolean signer=false;
        if(info.signingInfo!=null)for(Signature signature:info.signingInfo.getApkContentsSigners())
            if(SIGNER.equals(hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()))))signer=true;
        if(!signer || info.getLongVersionCode()<6)throw new IOException("+PLUS AI's installed publisher/version is not supported.");
        ServiceInfo endpoint=context.getPackageManager().getServiceInfo(new ComponentName(PACKAGE,PACKAGE+".AiService"),0);
        if(!endpoint.enabled || !endpoint.exported || !PERMISSION.equals(endpoint.permission))throw new IOException("+PLUS AI's service contract is unavailable.");
        return info;
    }
    private synchronized IAiService connect()throws Exception{
        trusted(context);
        if(context.checkSelfPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED)throw new PlusAiProtocol.Failure(403,"provider_permission","Allow Vox to use +PLUS AI first.");
        if(uncertain)throw new PlusAiProtocol.Failure(503,"provider_uncertain","An earlier provider operation has no terminal result. Check +PLUS AI before restarting the adapter.");
        if(service!=null && service.asBinder().isBinderAlive())return service;
        if(connection!=null){try{context.unbindService(connection);}catch(IllegalArgumentException ignored){}connection=null;service=null;}
        CountDownLatch ready=new CountDownLatch(1);
        final IAiService[] bound=new IAiService[1];
        ServiceConnection next=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder binder){bound[0]=IAiService.Stub.asInterface(binder);ready.countDown();}
            @Override public void onNullBinding(ComponentName name){ready.countDown();}
            @Override public void onBindingDied(ComponentName name){ready.countDown();}
            @Override public void onServiceDisconnected(ComponentName name){ }
        };
        if(!context.bindService(new Intent("app.plusos.ai.BIND").setComponent(new ComponentName(PACKAGE,PACKAGE+".AiService")),next,Context.BIND_AUTO_CREATE))
            throw new IOException("+PLUS AI could not be bound.");
        connection=next;
        if(!ready.await(10,TimeUnit.SECONDS) || bound[0]==null){context.unbindService(next);connection=null;throw new IOException("+PLUS AI did not connect.");}
        service=bound[0];return service;
    }
    JSONArray models()throws Exception{return new JSONObject(connect().models()).getJSONArray("models");}
    @Override public JSONObject generate(PlusAiProtocol.Request request,String backend)throws Exception{
        IAiService remote=connect();
        Reply preparation=new Reply();
        try{remote.prepare(request.model,backend,preparation);preparation.await(remote,12*60);}
        catch(Exception unconfirmed){uncertain=remote.asBinder().isBinderAlive();throw unconfirmed;}
        preparation.requireSuccess();
        if(!request.model.equals(new JSONObject(preparation.result).optString("model")))
            throw new PlusAiProtocol.Failure(502,"provider_model_changed","The provider did not prepare the selected model.");
        if(request.cancelled.get())throw new PlusAiProtocol.Failure(499,"request_cancelled","The client stopped waiting before generation began.");
        Reply generation=new Reply();
        // A timed-out HTTP caller never grants authority to cancel another app's shared generation.
        // Retain ownership until the actual terminal callback/death, bounded by the reviewed host's 10-minute limit.
        try{remote.generate(request.nativeRequest.toString(),generation);generation.await(remote,12*60);}catch(Exception unconfirmed){uncertain=remote.asBinder().isBinderAlive();throw unconfirmed;}
        generation.requireSuccess();return new JSONObject(generation.result);
    }
    @Override public synchronized boolean release(){
        if(uncertain)return false;
        IAiService old=service;ServiceConnection oldConnection=connection;service=null;connection=null;
        if(old!=null)try{old.release();}catch(Exception unavailable){if(old.asBinder().isBinderAlive()){service=old;connection=oldConnection;uncertain=true;return false;}}
        if(oldConnection!=null)try{context.unbindService(oldConnection);}catch(IllegalArgumentException ignored){ }
        return true;
    }
    private static final class Reply extends IAiCallback.Stub {
        final CountDownLatch terminal=new CountDownLatch(1);
        volatile String error, result;
        @Override public void onReady(String info){complete(info,null);}
        @Override public void onToken(String text){ /* Full authenticated provider result is validated before delivery. */ }
        @Override public void onResult(String json){complete(json,null);}
        @Override public void onError(String code,String message){complete(null,code);}
        private synchronized void complete(String json,String code){if(terminal.getCount()==0)return;result=json;error=code;terminal.countDown();}
        void await(IAiService remote,int seconds)throws Exception{
            IBinder.DeathRecipient death=terminal::countDown;
            try{remote.asBinder().linkToDeath(death,0);if(!terminal.await(seconds,TimeUnit.SECONDS))throw new IOException("Provider result is uncertain; model lease retained for manual review.");}
            finally{try{remote.asBinder().unlinkToDeath(death,0);}catch(Exception ignored){ }}
            if(result==null && error==null)throw new IOException("+PLUS AI disconnected before returning a result.");
        }
        void requireSuccess()throws PlusAiProtocol.Failure{
            if(error==null)return;
            if(error.equals("BUSY"))throw new PlusAiProtocol.Failure(503,"provider_busy","+PLUS AI is processing another app's request. Try later.");
            if(error.equals("NO_MODEL"))throw new PlusAiProtocol.Failure(503,"model_unavailable","Download and verify the selected model in +PLUS AI.");
            throw new PlusAiProtocol.Failure(502,"provider_failed","+PLUS AI could not complete this request. Check its model and context limit.");
        }
    }
    static String hex(byte[] bytes){StringBuilder out=new StringBuilder();for(byte value:bytes)out.append(String.format(java.util.Locale.ROOT,"%02x",value&255));return out.toString();}
}
