package dev.voxvargr.automation;

import android.content.Context;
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
import static org.junit.Assert.*;

/** Explicit host-orchestrated fixture. The model backend is synthetic, never represented as real inference. */
@RunWith(AndroidJUnit4.class)
public final class PlusAiStockFixture {
    @Test public void serveStockBudgie()throws Exception{
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("plus_stock_fixture")));
        Context context=ApplicationProvider.getApplicationContext();
        boolean lookupOnly="true".equals(InstrumentationRegistry.getArguments().getString("stock_lookup_only"));
        CountDownLatch finish=new CountDownLatch(1);AtomicInteger models=new AtomicInteger(),generations=new AtomicInteger();
        PlusAiEngine.Backend backend=new PlusAiEngine.Backend(){
            public JSONObject generate(PlusAiProtocol.Request request,String cpu)throws Exception{generations.incrementAndGet();finish.countDown();return new JSONObject().put("model",request.model).put("text","Hello, world. This cleanup stayed on this phone.");}
            public boolean release(){return true;}
        };
        PlusAiEngine engine=new PlusAiEngine(backend);
        PlusAiServer.Configuration configuration=new PlusAiServer.Configuration(){
            public boolean authorized(String header){return "Bearer stock-budgie-fixture-only".equals(header);}
            public String model(){models.incrementAndGet();if(lookupOnly)finish.countDown();return "vox-stock-fixture";}
            public String backend(){return "cpu";}
        };
        File ready=new File(context.getCacheDir(),"plus-stock-ready.txt");
        PlusAiSettings.Transport mode=PlusAiSettings.Transport.valueOf(InstrumentationRegistry.getArguments().getString("stock_transport","HTTPS"));
        boolean audio="true".equals(InstrumentationRegistry.getArguments().getString("stock_audio_fixture"));
        try(PlusAiServer server=mode.listen(context,configuration,engine);
                StockAudioFixtureProxy proxy=audio?new StockAudioFixtureProxy(context,mode):null){
            server.start();try(FileOutputStream out=new FileOutputStream(ready)){out.write("Synthetic fixture listening; not real inference".getBytes(StandardCharsets.UTF_8));}
            finish.await(4,TimeUnit.MINUTES);
            // Leave time for the HTTP result to reach the original client.
            if(generations.get()>0 || lookupOnly)Thread.sleep(1000);
            try(FileOutputStream out=new FileOutputStream(new File(context.getCacheDir(),"plus-stock-result.json"))){out.write(new JSONObject().put("model_accesses",models.get()).put("synthetic_generations",generations.get()).put("synthetic_transcriptions",proxy==null?0:proxy.transcriptions.get()).toString().getBytes(StandardCharsets.UTF_8));}
            assertTrue("No authenticated stock-client request reached the fixture",models.get()>0);
            if(audio){assertTrue("No stock cleanup generation reached Vox",generations.get()>0);assertTrue(proxy.transcriptions.get()>0);}
        }finally{ready.delete();}
    }
}
