package dev.voxvargr.automation;

import org.junit.Test;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public final class PlusAiAdapterTest {
    private JSONObject wire()throws Exception{return new JSONObject().put("model","local-model").put("messages",new JSONArray()
        .put(new JSONObject().put("role","system").put("content","Fix punctuation; preserve meaning."))
        .put(new JSONObject().put("role","user").put("content","hello snow 雪")));}
    private PlusAiProtocol.Request request()throws Exception{return PlusAiProtocol.parse(wire(),"local-model");}
    private void rejected(JSONObject wire,int status)throws Exception{try{PlusAiProtocol.parse(wire,"local-model");fail();}catch(PlusAiProtocol.Failure failure){assertEquals(status,failure.status);}}
    @Test public void budgieSystemAndUserTextPreservedAndThinkingDisabled()throws Exception{
        PlusAiProtocol.Request parsed=request();assertEquals("Fix punctuation; preserve meaning.",parsed.nativeRequest.getString("system"));
        assertEquals("hello snow 雪",parsed.nativeRequest.getJSONArray("messages").getJSONObject(0).getString("content"));
        assertFalse(parsed.nativeRequest.getBoolean("thinking"));assertEquals(1024,parsed.nativeRequest.getInt("max_tokens"));
    }
    @Test public void modelRolesAndUnsupportedFeaturesAreRejected()throws Exception{
        rejected(wire().put("model","other"),404);rejected(wire().put("tools",new JSONArray()),400);
        rejected(wire().put("messages",new JSONArray().put(new JSONObject().put("role","tool").put("content","text"))),400);
        rejected(wire().put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content",new JSONArray()))),400);
    }
    @Test public void invalidLimitsAndLongInputsAreRefused()throws Exception{
        for(Object max:new Object[]{0,4097,1.5,"64"})rejected(wire().put("max_tokens",max),400);
        rejected(wire().put("temperature",-1),400);rejected(wire().put("temperature","0.2"),400);rejected(wire().put("stream","true"),400);
        JSONObject wire=wire();wire.getJSONArray("messages").getJSONObject(1).put("content","x".repeat(50*1024));rejected(wire,413);
    }
    @Test public void misplacedSystemMessageAndEmptyConversationAreRefused()throws Exception{
        rejected(wire().put("messages",new JSONArray()),400);
        rejected(wire().put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content","a")).put(new JSONObject().put("role","system").put("content","b"))),400);
    }
    @Test public void malformedUtf8AndDeepJsonCannotReachRecursiveParser()throws Exception{
        try{PlusAiProtocol.decode(new byte[]{(byte)0xc3,0x28});fail();}catch(java.nio.charset.CharacterCodingException expected){}
        try{PlusAiProtocol.decode(("{\"x\":"+"[".repeat(30)+"0"+"]".repeat(30)+"}").getBytes(StandardCharsets.UTF_8));fail();}catch(PlusAiProtocol.Failure expected){}
        assertEquals("[]{}",PlusAiProtocol.decode("{\"text\":\"[]{}\"}".getBytes(StandardCharsets.UTF_8)).getString("text"));
    }
    @Test public void wrongProviderModelNeverProducesSuccessfulCompletion()throws Exception{
        try{PlusAiProtocol.completion(request(),new JSONObject().put("model","wrong").put("text","untrusted answer"));fail();}catch(PlusAiProtocol.Failure expected){assertEquals("provider_model_changed",expected.code);}
        JSONObject good=PlusAiProtocol.completion(request(),new JSONObject().put("model","local-model").put("text","Hello, snow 雪."));
        assertEquals("Hello, snow 雪.",good.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"));
    }
    private static class Backend implements PlusAiEngine.Backend {
        final AtomicInteger calls=new AtomicInteger(), releases=new AtomicInteger();
        volatile CountDownLatch block;
        @Override public JSONObject generate(PlusAiProtocol.Request request,String backend)throws Exception{
            calls.incrementAndGet();CountDownLatch current=block;if(current!=null)current.await(5,TimeUnit.SECONDS);
            return new JSONObject().put("model",request.model).put("text","done");
        }
        @Override public boolean release(){releases.incrementAndGet();return true;}
    }
    @Test public void outputAtTokenCeilingIsMarkedAsLengthRatherThanComplete()throws Exception{
        PlusAiProtocol.Request request=request();
        JSONObject result=new JSONObject().put("model",request.model).put("text","partial").put("decode_tokens",request.nativeRequest.getInt("max_tokens"));
        assertEquals("length",PlusAiProtocol.completion(request,result).getJSONArray("choices").getJSONObject(0).getString("finish_reason"));
    }
    @Test public void idleReleaseWaitsForLastQueuedJobAndResetsForNewWork()throws Exception{
        Backend backend=new Backend();
        try(PlusAiEngine engine=new PlusAiEngine(backend,150)){
            engine.submit(request(),"cpu").get(1,TimeUnit.SECONDS);
            Thread.sleep(80);backend.block=new CountDownLatch(1);
            Future<?> active=engine.submit(request(),"cpu"),queued=engine.submit(request(),"cpu");
            Thread.sleep(220);assertEquals(0,backend.releases.get());assertEquals(2,engine.pending());
            backend.block.countDown();active.get(1,TimeUnit.SECONDS);queued.get(1,TimeUnit.SECONDS);
            Thread.sleep(70);assertEquals(0,backend.releases.get());
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(backend.releases.get()==0&&System.nanoTime()<until)Thread.sleep(10);
            assertEquals(1,backend.releases.get());assertEquals(3,backend.calls.get());assertTrue(engine.state().contains("released"));
        }
    }
    @Test public void queueIsBoundedAndClosingSkipsUnstartedJobs()throws Exception{
        Backend backend=new Backend();backend.block=new CountDownLatch(1);PlusAiEngine engine=new PlusAiEngine(backend,50);
        try{
            Future<?> first=engine.submit(request(),"cpu");long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(backend.calls.get()==0&&System.nanoTime()<until)Thread.sleep(5);
            for(int i=0;i<4;i++)engine.submit(request(),"cpu");
            try{engine.submit(request(),"cpu");fail();}catch(PlusAiProtocol.Failure full){assertEquals(429,full.status);}
            engine.close();backend.block.countDown();first.get(1,TimeUnit.SECONDS);Thread.sleep(80);assertEquals(1,backend.calls.get());
        }finally{backend.block.countDown();engine.close();}
    }
    @Test public void uncertainReleaseIsNeverReportedAsFreed()throws Exception{
        Backend backend=new Backend(){@Override public boolean release(){return false;}};
        try(PlusAiEngine engine=new PlusAiEngine(backend,20)){engine.submit(request(),"cpu").get();Thread.sleep(80);assertTrue(engine.state().contains("uncertain"));}
    }
    @Test public void replacementWaitsForAcceptedWorkAndConfirmedLeaseRelease()throws Exception{
        Backend backend=new Backend();backend.block=new CountDownLatch(1);PlusAiEngine engine=new PlusAiEngine(backend,50);
        Future<?> job=engine.submit(request(),"cpu");
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(backend.calls.get()==0&&System.nanoTime()<until)Thread.sleep(5);
        assertEquals(1,backend.calls.get());engine.close();assertFalse(engine.canReplace());
        backend.block.countDown();job.get(1,TimeUnit.SECONDS);
        until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(!engine.canReplace()&&System.nanoTime()<until)Thread.sleep(5);
        assertTrue(engine.canReplace());assertEquals(1,backend.releases.get());
        PlusAiEngine uncertain=new PlusAiEngine(new Backend(){@Override public boolean release(){return false;}});
        uncertain.close();assertFalse(uncertain.canReplace());
    }
}
