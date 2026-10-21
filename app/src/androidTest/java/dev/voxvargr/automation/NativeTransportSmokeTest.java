package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Loads the real packaged JNI library, starts tsnet and checks un-enrolled lifecycle. */
@RunWith(AndroidJUnit4.class)
public class NativeTransportSmokeTest {
    @Test public void realNativeStartsWithReceivingOffAndRestartsWithoutDiscardingState() throws Exception {
        Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory=new File(base.getCacheDir(),"native-test-"+UUID.randomUUID());
        assertTrue(directory.mkdirs());
        Context isolated=new ContextWrapper(base) {
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){return directory;}
        };
        Map<String,byte[]> state=new HashMap<>();
        NativeTransport.State persistent=new NativeTransport.State() {
            @Override public synchronized byte[] read(String key){byte[] v=state.get(key);return v==null?null:v.clone();}
            @Override public synchronized void write(String key,byte[] value){if(value==null)state.remove(key);else state.put(key,value.clone());}
        };
        CountDownLatch authorizationPage=new CountDownLatch(1);
        AtomicReference<String> loginURL=new AtomicReference<>("");
        NativeTransport first=new NativeTransport(isolated,persistent,(kind,payload)->{
            if("auth".equals(kind)){loginURL.set(new JSONObject(payload).optString("url"));authorizationPage.countDown();}
            return "{\"ok\":true}";
        });
        try {
            assertTrue(new JSONObject(first.start()).optBoolean("ok"));
            JSONObject receive=new JSONObject(first.command("{\"op\":\"receive\",\"enabled\":false,\"storageReady\":false}"));
            assertTrue(receive.toString(),receive.optBoolean("ok"));
            JSONObject snapshot=new JSONObject(first.command("{\"op\":\"status\"}"));
            assertEquals("1.104.2",snapshot.getString("version"));
            assertTrue(snapshot.optBoolean("receiveDefaultOff"));
            assertNotEquals("Error",snapshot.optString("state"));
            assertTrue(new JSONObject(first.command("{\"op\":\"waiting\"}")).optBoolean("ok"));
            assertTrue(new JSONObject(first.command("{\"op\":\"login\"}")).optBoolean("ok"));
            assertTrue("The real Android node did not obtain an interactive authorization page",authorizationPage.await(30,TimeUnit.SECONDS));
            assertEquals("https",android.net.Uri.parse(loginURL.get()).getScheme());
            assertFalse("Creating a login URL must not count as enrollment",new JSONObject(first.command("{\"op\":\"status\"}")).optBoolean("connected"));
        } finally {first.close();}
        // A second real instance must not race the first one's state directory/lock.
        NativeTransport second=new NativeTransport(isolated,persistent,(kind,payload)->"{\"ok\":true}");
        try {
            assertTrue(new JSONObject(second.start()).optBoolean("ok"));
            assertTrue(new JSONObject(second.command("{\"op\":\"receive\",\"enabled\":false,\"storageReady\":false}")).optBoolean("ok"));
            assertNotEquals("Error",new JSONObject(second.command("{\"op\":\"status\"}")).optString("state"));
        } finally {second.close();}
    }
}
