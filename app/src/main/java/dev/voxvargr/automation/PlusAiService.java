package dev.voxvargr.automation;

import android.app.Service;
import android.content.*;
import android.os.IBinder;
import org.json.*;
import java.util.concurrent.Future;

/** Explicit user-enabled local API. No boot start, restart loop, wake lock, alarm, VPN or tailnet lease. */
public final class PlusAiService extends Service {
    private static volatile PlusAiService active;
    private static volatile PlusAiEngine retiring;
    private static volatile String last="Adapter off";
    private volatile PlusAiServer server;
    private volatile PlusAiEngine engine;
    private volatile boolean stopped;
    static String state(){PlusAiService service=active;PlusAiEngine engine=service==null?retiring:service.engine;return last+(engine==null?"":"\n"+engine.state());}
    static boolean running(){return active!=null;}
    static Future<JSONObject> test()throws Exception{
        PlusAiService service=active;if(service==null||service.engine==null)throw new IllegalStateException("Enable the adapter first.");
        PlusAiSettings settings=new PlusAiSettings(service);
        JSONObject body=new JSONObject().put("model",settings.model()).put("max_tokens",64).put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content","Reply with exactly: local AI ready.")));
        return service.engine.submit(PlusAiProtocol.parse(body,settings.model()),settings.backend());
    }
    private static synchronized boolean previousReleased(){if(retiring!=null && retiring.canReplace())retiring=null;return retiring==null;}
    static void enable(Context context){if(!previousReleased())throw new IllegalStateException("The previous model operation has not safely released. Wait for it to finish, or review an uncertain provider outcome before restarting.");context.startForegroundService(new Intent(context,PlusAiService.class));}
    static void disable(Context context){context.stopService(new Intent(context,PlusAiService.class));}
    @Override public void onCreate(){
        super.onCreate();OngoingNotification.start(this,"Local AI adapter — loopback only");
        if(!previousReleased()){last="Adapter off; previous provider operation still owns its lease";stopSelf();return;}
        active=this;
        PlusAiSettings settings=new PlusAiSettings(this);
        PlusAiSettings.Transport transport=settings.transport();
        last="Starting local "+transport+" adapter";
        Thread start=new Thread(()->{
            PlusAiEngine created=null;
            try{
                PlusAiAndroidBackend.trusted(this);
                if(settings.model().isEmpty())throw new IllegalStateException();
                created=new PlusAiEngine(new PlusAiAndroidBackend(this));
                PlusAiServer made=transport.listen(this,settings,created);
                synchronized(this){if(stopped){made.close();return;}engine=created;server=made;made.start();last="Listening only on "+transport.base();}
            }catch(Exception unavailable){
                if(created!=null)created.close();
                synchronized(this){
                    if(stopped)return;
                    last=transport+" adapter could not start. Check provider permission, model and port "+PlusAiSettings.PORT+"."
                            +(transport==PlusAiSettings.Transport.HTTPS?" Also check the HTTPS identity.":"");
                    stopSelf();
                }
            }
        },"vox-local-ai-start");start.setDaemon(true);start.start();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onDestroy(){synchronized(this){stopped=true;if(server!=null)server.close();if(active==this){synchronized(PlusAiService.class){retiring=engine;active=null;}if(last.startsWith("Listening")||last.startsWith("Starting"))last="Adapter off";}}OngoingNotification.stop(this);super.onDestroy();}
}
