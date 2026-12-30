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
import java.util.zip.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PlusAiAndroidTest {
    private final Context context=ApplicationProvider.getApplicationContext();
    @Test public void perInstallTlsAndModuleExportNeverContainPrivateKeys()throws Exception{
        PlusAiTls tls=new PlusAiTls(context);assertNotNull(tls.serverContext());
        File exported=tls.exportPublicCa();
        assertTrue(exported.getName().endsWith(".crt"));
        assertArrayEquals(tls.certificate().getEncoded(),read(new FileInputStream(exported)));
        assertTrue(tls.certificate().getBasicConstraints()>=0);
        String name=tls.certificateFileName();File module=tls.exportTrustModule();
        boolean cert=false,service=false;
        try(ZipFile zip=new ZipFile(module)){
            java.util.Enumeration<? extends ZipEntry> files=zip.entries();while(files.hasMoreElements()){
                ZipEntry entry=files.nextElement();assertFalse(entry.getName().contains("p12"));assertFalse(entry.getName().contains("password"));
                String content=new String(read(zip.getInputStream(entry)),StandardCharsets.UTF_8);
                assertFalse(content.contains("PRIVATE KEY"));
                cert|=entry.getName().equals("system/etc/security/cacerts/"+name)&&content.contains("BEGIN CERTIFICATE");
                service|=entry.getName().equals("service.sh")&&content.contains("nsenter")&&content.contains("while");
            }
        }assertTrue(cert);assertTrue(service);
        // Public test artifact for the isolated emulator's explicit trust installation.
        try(ZipFile zip=new ZipFile(module);InputStream in=zip.getInputStream(zip.getEntry("system/etc/security/cacerts/"+name));OutputStream out=new FileOutputStream(new File(context.getCacheDir(),"plus-ai-test-ca.0"))){copy(in,out);}
    }
    @Test public void httpUsesActualClientKeysWithoutCreatingOrReplacingTls()throws Exception{
        PlusAiSettings settings=new PlusAiSettings(context);
        String originalMode=settings.prefs().getString("transport",null),originalModel=settings.prefs().getString("model",null);
        File identity=new File(context.getNoBackupFilesDir(),"plus-ai-tls/identity.p12");
        boolean hadDirectory=PlusAiTls.hasIdentityDirectory(context);
        long modified=identity.lastModified();
        String key=settings.newKey("localhost-http-test");
        AtomicInteger calls=new AtomicInteger();
        try{
            settings.prefs().edit().remove("transport").putString("model","fixture").commit();
            assertEquals(PlusAiSettings.Transport.HTTPS,settings.transport());
            settings.selectTransport(PlusAiSettings.Transport.HTTP);
            settings.selectModel("fixture");
            PlusAiSettings restored=new PlusAiSettings(context);
            assertEquals(PlusAiSettings.Transport.HTTP,restored.transport());
            assertTrue(restored.authorized("Bearer "+key));
            PlusAiEngine engine=new PlusAiEngine(new PlusAiEngine.Backend(){
                public JSONObject generate(PlusAiProtocol.Request request,String cpu)throws Exception{
                    calls.incrementAndGet();return new JSONObject().put("model",request.model).put("text","Fixture response.");
                }
                public boolean release(){return true;}
            });
            try(PlusAiServer server=restored.transport().listen(context,restored,engine)){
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
            try(java.net.ServerSocket replacement=new java.net.ServerSocket()){
                replacement.setReuseAddress(true);
                replacement.bind(new java.net.InetSocketAddress("127.0.0.1",8768));
            }
            assertEquals(hadDirectory,PlusAiTls.hasIdentityDirectory(context));
            assertEquals(modified,identity.lastModified());
        }finally{
            settings.prefs().edit().putString("transport",originalMode).putString("model",originalModel).commit();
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
    @Test public void rootInstallerRequiresVerifiedStagingAndReportsConflicts()throws Exception{
        java.util.concurrent.atomic.AtomicReference<String> command=new java.util.concurrent.atomic.AtomicReference<>();
        String result=PlusAiRootTrust.install(context,(script,timeout)->{command.set(script);return new RootShell.ShellResult(true,0,"VoxTrust:staged");});
        assertTrue(result.contains("Reboot manually"));assertTrue(command.get().contains("sha256sum"));assertTrue(command.get().contains("ksud module install"));
        for(RootShell.ShellResult outcome:new RootShell.ShellResult[]{new RootShell.ShellResult(true,0,"generic success"),new RootShell.ShellResult(false,112,""),new RootShell.ShellResult(false,-1,"")}){
            try{PlusAiRootTrust.install(context,(script,timeout)->outcome);fail("Unverified stage must not be accepted");}catch(IOException expected){}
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
            assertTrue(text.toString(),text.stream().anyMatch(t->t.startsWith("+plus AI ")));assertFalse(text.stream().anyMatch(t->t.startsWith("Call transcripts ")));
        });}finally{instrumentation.runOnMainSync(screen::finish);}
    }
    private static void collect(View view,java.util.List<String> text){if(view instanceof TextView)text.add(((TextView)view).getText().toString());if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),text);}}
    private static byte[] read(InputStream input)throws IOException{try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){copy(in,out);return out.toByteArray();}}
    private static void copy(InputStream in,OutputStream out)throws IOException{byte[] buffer=new byte[8192];int count;while((count=in.read(buffer))!=-1)out.write(buffer,0,count);}
}
