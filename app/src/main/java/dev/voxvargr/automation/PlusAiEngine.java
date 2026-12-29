package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One bounded queue and one event-driven idle deadline. No polling, alarm or wake lock. */
final class PlusAiEngine implements AutoCloseable {
    static final long IDLE_MS=30_000L;
    interface Backend {
        JSONObject generate(PlusAiProtocol.Request request, String backend) throws Exception;
        boolean release();
    }
    private final Backend backend;
    private final ThreadPoolExecutor worker;
    private final ScheduledThreadPoolExecutor idle;
    private final Object lock=new Object();
    private final long idleMs;
    private ScheduledFuture<?> releaseTask;
    private int pending;
    private PlusAiProtocol.Request activeRequest;
    private boolean closed;
    private boolean releaseConfirmed=true;
    private volatile String state="No model lease";
    PlusAiEngine(Backend backend){this(backend,IDLE_MS);}
    PlusAiEngine(Backend backend,long idleMs){
        this.backend=backend;this.idleMs=idleMs;
        worker=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->{Thread t=new Thread(r,"vox-local-ai-job");t.setDaemon(true);return t;});
        idle=new ScheduledThreadPoolExecutor(0,r->{Thread t=new Thread(r,"vox-local-ai-idle");t.setDaemon(true);return t;});
        idle.setRemoveOnCancelPolicy(true);idle.setKeepAliveTime(1,TimeUnit.SECONDS);
    }
    Future<JSONObject> submit(PlusAiProtocol.Request request,String deviceBackend)throws PlusAiProtocol.Failure{
        synchronized(lock){
            if(closed)throw new PlusAiProtocol.Failure(503,"adapter_stopping","The adapter is stopping.");
            if(pending>=5)throw new PlusAiProtocol.Failure(429,"queue_full","Local AI queue is full. Try later.");
            pending++;if(releaseTask!=null){releaseTask.cancel(false);releaseTask=null;idle.setCorePoolSize(0);}
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(110);
            FutureTask<JSONObject> future=new FutureTask<>(()->{
                synchronized(lock){if(closed || request.cancelled.get())throw new PlusAiProtocol.Failure(503,"adapter_stopping","The adapter stopped before this queued request began.");activeRequest=request;}
                if(System.nanoTime()>deadline)throw new PlusAiProtocol.Failure(504,"queue_timeout","The queued request expired before generation.");
                synchronized(lock){releaseConfirmed=false;}
                state="Generating on device";
                return PlusAiProtocol.completion(request,backend.generate(request,deviceBackend));
            });
            try{worker.execute(()->{try{future.run();}finally{finished();}});}
            catch(RejectedExecutionException full){pending--;if(pending==0)scheduleRelease();throw new PlusAiProtocol.Failure(429,"queue_full","Local AI queue is full. Try later.");}
            state="Queued or running: "+pending;
            return future;
        }
    }
    private void finished(){synchronized(lock){activeRequest=null;pending--;if(pending==0){if(closed)releaseNow();else scheduleRelease();}else state="Queued or running: "+pending;}}
    private void scheduleRelease(){
        state="Queue empty; releasing model lease in 30 seconds";
        idle.setCorePoolSize(1);
        releaseTask=idle.schedule(()->{synchronized(lock){if(pending==0)releaseNow();}},idleMs,TimeUnit.MILLISECONDS);
    }
    private void releaseNow(){releaseConfirmed=backend.release();state=releaseConfirmed?"Model lease released":"Provider outcome uncertain; lease retained for manual review";releaseTask=null;idle.setCorePoolSize(0);}
    String state(){return state;}
    int pending(){synchronized(lock){return pending;}}
    boolean canReplace(){synchronized(lock){return closed && pending==0 && releaseConfirmed;}}
    @Override public void close(){synchronized(lock){if(closed)return;closed=true;if(activeRequest!=null)activeRequest.cancelled.set(true);if(releaseTask!=null)releaseTask.cancel(false);worker.shutdown();if(pending==0)releaseNow();idle.shutdown();}}
}
