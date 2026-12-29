#!/usr/bin/env python3
"""Compile the modified service against lightweight Android mocks and check its logic.

These are host tests, NOT an Android SDK build or device/emulator tests.
Run: python3 tests/test_cooling_service_host.py (JDK 17+ and Python 3 required).
"""
from pathlib import Path
import subprocess, shutil, tempfile, atexit
from host_tools import java_tool
ROOT = Path(__file__).resolve().parents[1]
TEMP = tempfile.TemporaryDirectory(prefix="vox-cooling-host-")
atexit.register(TEMP.cleanup)
base = Path(TEMP.name)
fixtures={
'dev/voxvargr/automation/OngoingNotification.java':'''package dev.voxvargr.automation; import android.app.Service; final class OngoingNotification { static void start(Service service,String text){} static void update(Service service,String text){} static void stop(Service service){} }''',
'android/content/Context.java':'''package android.content; public class Context { public static final int RECEIVER_NOT_EXPORTED=4; public BroadcastReceiver receiver; public IntentFilter filter; public final ContentResolver resolver=new ContentResolver(); public ContentResolver getContentResolver(){return resolver;} public <T> T getSystemService(Class<T> c){return null;} public String getString(int id){return "";} public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){receiver=r;filter=f;return null;} public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,int flags){return registerReceiver(r,f);} public void unregisterReceiver(BroadcastReceiver r){receiver=null;} }''',
'android/content/ContentResolver.java':'''package android.content;
import android.database.ContentObserver; import android.net.Uri; import java.util.*;
public class ContentResolver {
 public final Map<String,ContentObserver> observers=new HashMap<>();
 public int registrations,unregistrations;
 public void registerContentObserver(Uri uri,boolean descendants,ContentObserver observer){observers.put(uri.toString(),observer);registrations++;}
 public void unregisterContentObserver(ContentObserver observer){observers.values().removeIf(v->v==observer);unregistrations++;}
}''',
'android/database/ContentObserver.java':'''package android.database; import android.os.Handler; public abstract class ContentObserver { public ContentObserver(Handler h){} public void onChange(boolean selfChange){} }''',
'android/net/Uri.java':'''package android.net; public class Uri { private final String value; private Uri(String value){this.value=value;} public static Uri parse(String value){return new Uri(value);} public String toString(){return value;} }''',
'android/content/Intent.java':'''package android.content; import java.util.*; public class Intent { public static final String ACTION_BATTERY_CHANGED="battery",ACTION_POWER_CONNECTED="plugged",ACTION_POWER_DISCONNECTED="unplugged",ACTION_SCREEN_ON="screen-on",ACTION_SCREEN_OFF="screen-off",ACTION_USER_PRESENT="unlocked"; private String action; private final Map<String,Integer> extras=new HashMap<>(); public Intent(String a){action=a;} public String getAction(){return action;} public int getIntExtra(String k,int d){return extras.getOrDefault(k,d);} public Intent putExtra(String k,int v){extras.put(k,v);return this;} }''',
'android/content/IntentFilter.java':'''package android.content; import java.util.*; public class IntentFilter { public final Set<String> actions=new HashSet<>(); public void addAction(String s){actions.add(s);} }''',
'android/content/BroadcastReceiver.java':'''package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context c,Intent i); }''',
'android/app/Service.java':'''package android.app; import android.content.*; import android.os.*; public class Service extends Context { public static final int START_NOT_STICKY=2,START_STICKY=1; public boolean stopped; public void onCreate(){} public int onStartCommand(Intent i,int f,int id){return 1;} public void onDestroy(){} public void onTaskRemoved(Intent i){} public IBinder onBind(Intent i){return null;} public void startForeground(int id,Notification n){} public void stopSelf(){stopped=true;} }''',
'android/app/Notification.java':'''package android.app; import android.content.*; public class Notification { public static class Builder { public Builder(Context c){} public Builder(Context c,String s){} public Builder setSmallIcon(int i){return this;} public Builder setContentTitle(String s){return this;} public Builder setContentText(String s){return this;} public Builder setOngoing(boolean b){return this;} public Notification build(){return new Notification();} } }''',
'android/app/NotificationChannel.java':'''package android.app; public class NotificationChannel { public NotificationChannel(String a,String b,int c){} }''',
'android/app/NotificationManager.java':'''package android.app; public class NotificationManager {public static final int IMPORTANCE_LOW=2; public void createNotificationChannel(NotificationChannel c){} }''',
'android/os/BatteryManager.java':'''package android.os; public class BatteryManager {public static final String EXTRA_TEMPERATURE="temp",EXTRA_PLUGGED="plug";}''',
'android/os/Build.java':'''package android.os; public class Build {public static class VERSION {public static int SDK_INT=36;} public static class VERSION_CODES {public static final int O=26,TIRAMISU=33;} }''',
'android/os/Looper.java':'''package android.os; public class Looper {public static Looper getMainLooper(){return new Looper();}}''',
'android/os/IBinder.java':'''package android.os; public interface IBinder {}''',
'android/os/PowerManager.java':'''package android.os; public class PowerManager {public static final String ACTION_DEVICE_IDLE_MODE_CHANGED="idle";}''',
'android/os/SystemClock.java':'''package android.os; public class SystemClock { public static long now=10000; public static long elapsedRealtime(){return now;} }''',
'android/os/Handler.java':'''package android.os; import java.util.*; public class Handler {public final List<Runnable> queued=new ArrayList<>(); public Handler(Looper l){} public synchronized boolean post(Runnable r){queued.add(r);return true;} public synchronized boolean postDelayed(Runnable r,long d){queued.add(r);return true;} public synchronized void removeCallbacks(Runnable r){queued.removeIf(v->v==r);} }''',
'dev/voxvargr/automation/AutomationPrefs.java':'''package dev.voxvargr.automation; import android.content.*; import java.util.*; class AutomationPrefs {static final String ENABLED_COOLING="cooling",ENABLED_REDMAGIC_IDLE_PUMP="idle",COOLING_LEVEL="level",COOLING_BOOST_UNTIL_MS="boost"; static final Map<String,Object> values=new HashMap<>(); static final List<String> logs=new ArrayList<>(); static boolean enabled(Context c,String k,boolean d){return (Boolean)values.getOrDefault(k,d);} static Prefs get(Context c){return new Prefs();} static void log(Context c,String s){logs.add(s);} static class Prefs {int getInt(String k,int d){return (Integer)values.getOrDefault(k,d);} long getLong(String k,long d){return (Long)values.getOrDefault(k,d);} Prefs edit(){return this;} Prefs putInt(String k,int v){values.put(k,v);return this;} Prefs putLong(String k,long v){values.put(k,v);return this;} Prefs remove(String k){values.remove(k);return this;} void apply(){} } }''',
'dev/voxvargr/automation/RootShell.java':'''package dev.voxvargr.automation; class RootShell {static class ShellResult {final boolean success;final String output;ShellResult(boolean s,String o){success=s;output=o;}}}''',
'dev/voxvargr/automation/RedMagicCoolingStatus.java':'''package dev.voxvargr.automation;
import android.content.*; import android.database.ContentObserver; import android.net.Uri; import java.util.*;
class RedMagicCoolingStatus {
 static boolean deviceEnabled=true,hideIcons=false;
 static int iconRepairs,iconRefreshes; static ContentObserver lastNotificationSource;
 static final List<String> commands=new ArrayList<>();
 static RootShell.ShellResult result=new RootShell.ShellResult(true,IdlePumpRepair.OK);
 static boolean enabled(Context c){return deviceEnabled;}
 static boolean applyIconPreferenceToCurrentHardware(Context c,String s){return true;}
 static void refreshIconPreferenceToCurrentHardware(Context c,ContentObserver observer,String s){notifyHiddenIconObservers(c,observer,s);}
 static boolean repairHiddenIconSettings(Context c,String s){iconRepairs++;return true;}
 static void notifyHiddenIconObservers(Context c,ContentObserver observer,String s){lastNotificationSource=observer;iconRefreshes++;}
 static Uri fanIconUri(){return Uri.parse("content://settings/global/fan_icon");}
 static Uri pumpIconUri(){return Uri.parse("content://settings/system/pump_icon");}
 static boolean hiddenIconsEnabled(Context c){return hideIcons;}
 static RootShell.ShellResult repairIdlePump(Context c){return runCommand(IdlePumpRepair.command(30),3000L);}
 static String applyLevelCommand(Context c,int i){return "level-"+i;}
 static String stopCommand(Context c){return "stop";}
 static int pumpSpeedForAppliedLevel(Context c,int i){return AutomationPrefs.enabled(c,AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP,true)?30:0;}
 static RootShell.ShellResult runCommand(String s,long t){commands.add(s);return result;}
}''',
'dev/voxvargr/automation/RedMagicLightsService.java':'''package dev.voxvargr.automation; import android.content.*; class RedMagicLightsService {static void notifyCoolingLevel(Context c){} }''',
'dev/voxvargr/automation/R.java':'''package dev.voxvargr.automation; class R {static class string {static int cooling_channel_name=1,cooling_notification_title=2,cooling_notification_text=3;} static class drawable {static int ic_launcher=1;} }''',
'dev/voxvargr/automation/ServiceHarness.java':'''package dev.voxvargr.automation;
import android.os.*; import android.content.*; import android.database.ContentObserver; import java.lang.reflect.*; import java.util.concurrent.*;
public class ServiceHarness {
 static int n=0;
 static void ok(boolean b,String why){if(!b)throw new AssertionError(why);n++;}
 static Object get(CoolingService s,String k)throws Exception {Field f=CoolingService.class.getDeclaredField(k);f.setAccessible(true);return f.get(s);}
 static void set(CoolingService s,String k,Object v)throws Exception {Field f=CoolingService.class.getDeclaredField(k);f.setAccessible(true);f.set(s,v);}
 static void call(CoolingService s,String k)throws Exception {Method m=CoolingService.class.getDeclaredMethod(k);m.setAccessible(true);synchronized(s){m.invoke(s);}}
 static void check(CoolingService s)throws Exception {SystemClock.now+=6000;call(s,"repairIdlePumpIfNeeded");}
 public static void main(String[] args)throws Exception {
  CoolingService s=new CoolingService();
  try {
   AutomationPrefs.values.put("level",0); set(s,"lastTempC",25f);
   check(s); ok(RedMagicCoolingStatus.commands.size()==1,"cached idle must check hardware");
   call(s,"repairIdlePumpIfNeeded");ok(RedMagicCoolingStatus.commands.size()==1,"checks rate limited");
   set(s,"lastCharging",true);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"charging excluded");
   set(s,"lastCharging",false);AutomationPrefs.values.put("idle",false);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"idle disabled excluded");
   AutomationPrefs.values.put("idle",true);AutomationPrefs.values.put("cooling",false);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"cooling disabled excluded");
   AutomationPrefs.values.put("cooling",true);RedMagicCoolingStatus.deviceEnabled=false;check(s);ok(RedMagicCoolingStatus.commands.size()==1,"device disabled excluded");
   RedMagicCoolingStatus.deviceEnabled=true;set(s,"boostUntilMs",System.currentTimeMillis()+100000);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"boost excluded");
   set(s,"boostUntilMs",0L);set(s,"lastTempC",40f);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"hot desired level excluded even with stale idle cache");
   set(s,"lastTempC",Float.NaN);check(s);ok(RedMagicCoolingStatus.commands.size()==1,"unknown temperature excluded");
   set(s,"lastTempC",25f);check(s);ok(RedMagicCoolingStatus.commands.size()==2,"idle recovery resumes");
   RedMagicCoolingStatus.result=new RootShell.ShellResult(false,"bad read");AutomationPrefs.logs.clear();check(s);check(s);ok(AutomationPrefs.logs.size()==1,"repeat failures logged once");
   RedMagicCoolingStatus.result=new RootShell.ShellResult(true,IdlePumpRepair.OK);check(s);
   RedMagicCoolingStatus.result=new RootShell.ShellResult(false,"bad read");check(s);ok(AutomationPrefs.logs.size()==2,"recovery resets failure log suppression");
   RedMagicCoolingStatus.result=new RootShell.ShellResult(true,IdlePumpRepair.REPAIRED);check(s);ok(AutomationPrefs.logs.get(2).contains("Idle pump restored"),"actual repair logged");
   ExecutorService pool=(ExecutorService)get(s,"executor");CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
   pool.execute(()->{entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
   entered.await(2,TimeUnit.SECONDS);call(s,"pollThermalFiles");
   s.onStartCommand(new Intent(CoolingService.ACTION_STOP),0,1);int atStop=RedMagicCoolingStatus.commands.size();
   release.countDown();pool.submit(()->{}).get(2,TimeUnit.SECONDS);check(s);
   ok(RedMagicCoolingStatus.commands.size()==atStop,"queued poll must not resurrect stopped cooling");
   ok("stop".equals(RedMagicCoolingStatus.commands.get(atStop-1)),"stop is last hardware command");
   s.onStartCommand(new Intent(CoolingService.ACTION_START),0,2);int afterStart=RedMagicCoolingStatus.commands.size();check(s);
   ok(RedMagicCoolingStatus.commands.size()==afterStart+1,"new start permits repair again");
   s.onCreate();
   ContentObserver observer=(ContentObserver)get(s,"iconSettingsObserver");
   ok(s.resolver.observers.size()==2 && s.resolver.observers.get(RedMagicCoolingStatus.fanIconUri().toString())==observer && s.resolver.observers.get(RedMagicCoolingStatus.pumpIconUri().toString())==observer,"both vendor icon observers retained");
   ok(s.resolver.registrations==2,"repeated starts do not register duplicate icon observers");
   ok(RedMagicCoolingStatus.lastNotificationSource==observer,"icon refresh excludes service observer to prevent feedback");
   RedMagicCoolingStatus.hideIcons=true;int iconBefore=RedMagicCoolingStatus.iconRepairs;
   observer.onChange(false);pool.submit(()->{}).get(2,TimeUnit.SECONDS);
   ok(RedMagicCoolingStatus.iconRepairs==iconBefore+1,"vendor setting drift still repairs icons");
   RedMagicCoolingStatus.hideIcons=false;observer.onChange(false);pool.submit(()->{}).get(2,TimeUnit.SECONDS);
   ok(RedMagicCoolingStatus.iconRepairs==iconBefore+1,"icon preference off disables observer repair");
   ok(s.filter.actions.contains(Intent.ACTION_SCREEN_OFF)&&s.filter.actions.contains(Intent.ACTION_SCREEN_ON)&&s.filter.actions.contains(Intent.ACTION_USER_PRESENT)&&s.filter.actions.contains(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED),"transition broadcasts registered");
   s.receiver.onReceive(s,new Intent(Intent.ACTION_SCREEN_OFF));s.receiver.onReceive(s,new Intent(Intent.ACTION_USER_PRESENT));
   Handler h=(Handler)get(s,"handler");Runnable r=(Runnable)get(s,"pumpRecheckRunnable");
   ok(java.util.Collections.frequency(h.queued,r)==1,"transition rechecks coalesced");
   s.receiver.onReceive(s,new Intent(Intent.ACTION_POWER_CONNECTED));int onPlug=RedMagicCoolingStatus.commands.size();check(s);
   ok(RedMagicCoolingStatus.commands.size()==onPlug,"plug transition still hands control to firmware");
   s.receiver.onReceive(s,new Intent(Intent.ACTION_POWER_DISCONNECTED));int onUnplug=RedMagicCoolingStatus.commands.size();check(s);
   ok(RedMagicCoolingStatus.commands.size()==onUnplug+1,"unplug transition resumes idle repair");
   Runnable iconGuard=(Runnable)get(s,"iconSyncGuardRunnable");
   ok(h.queued.contains(iconGuard),"periodic icon guard retained");
   s.onDestroy();ok(!h.queued.contains(r),"pending recheck removed on destroy");ok(pool.isShutdown(),"worker shut down");
   ok(s.resolver.observers.isEmpty() && s.resolver.unregistrations==1,"icon observers removed on destroy");
   ok(!h.queued.contains(iconGuard),"periodic icon guard removed on destroy");
   RedMagicCoolingStatus.hideIcons=true;observer.onChange(false);
   ok(RedMagicCoolingStatus.iconRepairs==iconBefore+1,"late observer callback after destroy cannot repair");
   int destroyed=RedMagicCoolingStatus.commands.size();check(s);ok(RedMagicCoolingStatus.commands.size()==destroyed,"destroyed service cannot repair");
   System.out.println(n+" service host checks passed (Android collaborators mocked)");
  } finally {s.onDestroy();}
 }
}'''
}
for p,s in fixtures.items():
    f=base/p; f.parent.mkdir(parents=True,exist_ok=True);f.write_text(s)
for name in ['CoolingService.java','IdlePumpRepair.java']:
    shutil.copyfile((ROOT / 'app/src/main/java/dev/voxvargr/automation')/name,base/'dev/voxvargr/automation'/name)
classes=base/'classes';classes.mkdir(exist_ok=True)
subprocess.run([java_tool('javac'),'--release','17','-d',str(classes),*[str(x) for x in base.rglob('*.java')]],check=True,timeout=30)
subprocess.run([java_tool('java'),'-cp',str(classes),'dev.voxvargr.automation.ServiceHarness'],check=True,timeout=10)
