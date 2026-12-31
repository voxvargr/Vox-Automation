package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.widget.*;
import android.view.*;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.nio.file.Files;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PlusAiAndroidTest {
    private final Context context=ApplicationProvider.getApplicationContext();
    @Test public void httpUsesActualClientKeysWithoutCreatingTls()throws Exception{
        PlusAiSettings settings=new PlusAiSettings(context);
        String originalModel=settings.prefs().getString("model",null);
        File identity=new File(context.getNoBackupFilesDir(),"plus-ai-tls/identity.p12");
        assertFalse(identity.exists());
        String key=settings.newKey("localhost-http-test");
        AtomicInteger calls=new AtomicInteger();
        try{
            settings.selectModel("fixture");
            PlusAiSettings restored=new PlusAiSettings(context);
            assertEquals("fixture",restored.model());
            assertTrue(restored.authorized("Bearer "+key));
            PlusAiEngine engine=new PlusAiEngine(new PlusAiEngine.Backend(){
                public JSONObject generate(PlusAiProtocol.Request request,String cpu)throws Exception{
                    calls.incrementAndGet();return new JSONObject().put("model",request.model).put("text","Fixture response.");
                }
                public boolean release(){return true;}
            });
            try(PlusAiServer server=new PlusAiServer(PlusAiSettings.PORT,restored,engine)){
                server.start();
                assertEquals(8768,server.port());
                try(java.net.ServerSocket duplicate=new java.net.ServerSocket()){
                    duplicate.setReuseAddress(true);
                    duplicate.bind(new java.net.InetSocketAddress("127.0.0.1",8768));
                    fail("The live adapter must own its port exclusively");
                }catch(java.net.BindException expected){/* Exclusive on Android. */}
                String response=cleanup(key);
                assertTrue(response,response.startsWith("HTTP/1.1 200 "));
                assertTrue(response.contains("Fixture response."));
                settings.revokeAll();
                assertTrue(cleanup(key).startsWith("HTTP/1.1 401 "));
                assertEquals(1,calls.get());
            }
            for(int i=0;i<25;i++){
                PlusAiEngine idle=new PlusAiEngine(new PlusAiEngine.Backend(){
                    public JSONObject generate(PlusAiProtocol.Request request,String backend){throw new AssertionError();}
                    public boolean release(){return true;}
                });
                try(PlusAiServer next=new PlusAiServer(PlusAiSettings.PORT,restored,idle)){
                    next.start();
                    assertTrue(cleanup(key).startsWith("HTTP/1.1 401 "));
                }
            }
            try(java.net.ServerSocket replacement=new java.net.ServerSocket()){
                replacement.setReuseAddress(true);
                replacement.bind(new java.net.InetSocketAddress("127.0.0.1",8768));
            }
            assertFalse(identity.exists());
        }finally{
            settings.prefs().edit().putString("model",originalModel).commit();
        }
    }
    private String cleanup(String key)throws IOException{
        String body="{\"model\":\"fixture\",\"messages\":[{\"role\":\"user\",\"content\":\"test\"}]}";
        try(java.net.Socket socket=new java.net.Socket("127.0.0.1",8768)){
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /v1/chat/completions HTTP/1.1\r\nHost: 127.0.0.1:8768\r\n"
                    +"Authorization: Bearer "+key+"\r\nContent-Type: application/json\r\nContent-Length: "+body.length()+"\r\n\r\n"+body)
                    .getBytes(StandardCharsets.US_ASCII));
            // A refused POST can close with unread request bytes. Read the exact HTTP frame.
            DataInputStream in=new DataInputStream(socket.getInputStream());
            StringBuilder headers=new StringBuilder();
            while(headers.length()<4096 && !headers.toString().endsWith("\r\n\r\n"))headers.append((char)in.readUnsignedByte());
            java.util.regex.Matcher length=java.util.regex.Pattern.compile("\r\nContent-Length: ([0-9]{1,5})\r\n").matcher(headers);
            assertTrue(length.find());
            byte[] result=new byte[Integer.parseInt(length.group(1))];
            in.readFully(result);
            return headers+new String(result,StandardCharsets.UTF_8);
        }
    }
    @Test public void clientsHaveIndependentKeysAndRevocationIsEffective()throws Exception{
        PlusAiSettings settings=new PlusAiSettings(context);String a=settings.newKey("fixture-a"),b=settings.newKey("fixture-b");
        assertTrue(settings.authorized("Bearer "+a));assertTrue(settings.authorized("Bearer "+b));assertFalse(settings.authorized("Bearer invalid"));
        String replacement=settings.newKey("fixture-a");assertFalse(settings.authorized("Bearer "+a));assertTrue(settings.authorized("Bearer "+replacement));assertTrue(settings.authorized("Bearer "+b));
        settings.revokeAll();assertFalse(settings.authorized("Bearer "+b));
    }
    @Test public void legacyResetIsScopedAndKeepsReplacementKeysOnRetry()throws Exception{
        PlusAiSettings current=new PlusAiSettings(context);
        SharedPreferences prefs=current.prefs();
        assertTrue(PlusAiLegacyCleanup.complete(prefs));
        SecureVault vault=new SecureVault(context);
        File storage=context.getNoBackupFilesDir();
        File secure=new File(storage,"secure");
        File identity=new File(storage,"plus-ai-tls");
        assertTrue(identity.isDirectory() || identity.mkdir());
        byte[] unrelated="preserve encrypted record".getBytes(StandardCharsets.UTF_8);
        vault.write("plus-ai-unrelated-fixture",unrelated);
        File unrelatedFile=new File(identity,"other-file");
        Files.write(unrelatedFile.toPath(),unrelated);
        java.util.Map<String,?> automation=AutomationPrefs.get(context).getAll();
        String priorModel=prefs.getString("model",null);
        String priorBackend=prefs.getString("backend",null);
        try{
            String oldKey=current.newKey("old-test-client");
            Files.move(new File(secure,"plus-ai-http-clients").toPath(),new File(secure,"plus-ai-clients").toPath());
            context.getSharedPreferences("plus-ai",0).edit().putString("transport","HTTPS")
                    .putString("model","legacy").putString("backend","gpu").commit();
            prefs.edit().clear().commit();
            assertEquals("",current.model());
            assertEquals("cpu",current.backend());
            assertFalse(current.authorized("Bearer "+oldKey));
            File[] targets={new File(secure,"plus-ai-clients.new"),new File(secure,"plus-ai-clients.bak"),
                    new File(secure,"plus-ai-tls-password"),new File(secure,"plus-ai-tls-password.new"),
                    new File(secure,"plus-ai-tls-password.bak"),new File(identity,"identity.p12"),
                    new File(identity,"identity.partial"),new File(context.getCacheDir(),"vox-plus-ai-local-ca.crt")};
            for(File f:targets)Files.write(f.toPath(),unrelated);
            // A nonempty directory in place of an expected file must survive and trigger a retry.
            File blocked=new File(context.getCacheDir(),"vox-plus-ai-local-trust.zip");
            assertTrue(blocked.mkdir());
            File occupant=new File(blocked,"keep");
            Files.write(occupant.toPath(),unrelated);
            PlusAiLegacyCleanup.run(context);
            assertFalse(PlusAiLegacyCleanup.complete(prefs));
            assertTrue(occupant.exists());
            assertFalse(new File(secure,"plus-ai-clients").exists());
            String replacement=current.newKey("replacement-test");
            current.selectModel("new-model");
            Files.delete(occupant.toPath());
            Files.delete(blocked.toPath());
            PlusAiLegacyCleanup.run(context);
            assertTrue(PlusAiLegacyCleanup.complete(prefs));
            PlusAiLegacyCleanup.run(context);
            for(File f:targets)assertFalse(f.getName(),f.exists());
            assertTrue(context.getSharedPreferences("plus-ai",0).getAll().isEmpty());
            assertEquals("new-model",new PlusAiSettings(context).model());
            assertTrue(new PlusAiSettings(context).authorized("Bearer "+replacement));
            assertFalse(current.authorized("Bearer "+oldKey));
            assertEquals(automation,AutomationPrefs.get(context).getAll());
            assertArrayEquals(unrelated,vault.read("plus-ai-unrelated-fixture"));
            assertArrayEquals(unrelated,Files.readAllBytes(unrelatedFile.toPath()));
        }finally{
            current.revokeAll();
            vault.delete("plus-ai-unrelated-fixture");
            Files.deleteIfExists(unrelatedFile.toPath());
            prefs.edit().putString("model",priorModel).putString("backend",priorBackend).commit();
        }
    }
    @Test public void realThirtySecondDeadlineReleasesOnlyAfterLastJobCompletes()throws Exception{
        CountDownLatch released=new CountDownLatch(1);AtomicLong time=new AtomicLong();
        PlusAiEngine.Backend backend=new PlusAiEngine.Backend(){
            public JSONObject generate(PlusAiProtocol.Request request,String cpu)throws Exception{return new JSONObject().put("model",request.model).put("text","fixture");}
            public boolean release(){time.compareAndSet(0,SystemClock.elapsedRealtime());released.countDown();return true;}
        };
        try(PlusAiEngine engine=new PlusAiEngine(backend)){
            JSONObject wire=new JSONObject().put("model","fixture").put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content","test")));
            engine.submit(PlusAiProtocol.parse(wire,"fixture"),"cpu").get(3,TimeUnit.SECONDS);long completed=SystemClock.elapsedRealtime();
            assertFalse(released.await(28,TimeUnit.SECONDS));assertTrue(released.await(7,TimeUnit.SECONDS));
            long elapsed=time.get()-completed;assertTrue("Released too early: "+elapsed,elapsed>=29_000);assertTrue("Late release: "+elapsed,elapsed<35_000);
            assertTrue(engine.state().contains("released"));
        }
    }
    @Test public void upgradeRetiresJobsAndComponentsWithoutDeletingSettings()throws Exception{
        context.getSharedPreferences("call_transcript_auto",0).edit().putBoolean("enabled",true).putBoolean("work_pending",true).commit();
        context.getSharedPreferences("call_transcripts",0).edit().putString("retirement-fixture","preserved").commit();
        TranscriptRetirement.apply(context);
        assertFalse(context.getSharedPreferences("call_transcript_auto",0).getBoolean("enabled",true));
        assertEquals("preserved",context.getSharedPreferences("call_transcripts",0).getString("retirement-fixture",""));
        for(android.app.job.JobInfo job:context.getSystemService(android.app.job.JobScheduler.class).getAllPendingJobs())assertFalse(job.getId()==0x43415554||job.getId()==0x43414c4c);
        PackageManager pm=context.getPackageManager();
        for(Class<?> type:new Class<?>[]{CallTranscriptService.class,CallTranscriptJobService.class,CallTranscriptAutoJobService.class})assertFalse(pm.getServiceInfo(new ComponentName(context,type),PackageManager.MATCH_DISABLED_COMPONENTS).enabled);
        assertFalse(pm.getReceiverInfo(new ComponentName(context,CallTranscriptAutoReceiver.class),PackageManager.MATCH_DISABLED_COMPONENTS).enabled);
    }
    @Test public void mainScreenHasPlusAiAndNoTranscriptSection()throws Exception{
        Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        Activity screen=instrumentation.startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{instrumentation.runOnMainSync(()->{
            java.util.List<String> text=new java.util.ArrayList<>();collect(screen.getWindow().getDecorView(),text);
            assertTrue(text.stream().anyMatch(t->t.contains(PlusAiSettings.BASE)));
            assertFalse(text.stream().anyMatch(t->t.contains("HTTPS trust") || t.contains("HTTPS certificate") || t.contains("Connection on this phone")));
            assertTrue(text.toString(),text.stream().anyMatch(t->t.startsWith("+plus AI ")));assertFalse(text.stream().anyMatch(t->t.startsWith("Call transcripts ")));
        });}finally{instrumentation.runOnMainSync(screen::finish);}
    }
    private static void collect(View view,java.util.List<String> text){if(view instanceof TextView)text.add(((TextView)view).getText().toString());if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),text);}}
}
