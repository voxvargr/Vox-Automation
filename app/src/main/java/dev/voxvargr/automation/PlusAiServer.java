package dev.voxvargr.automation;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.*;

/** One explicit loopback transport. Both use the same authenticated, bounded request handler. */
final class PlusAiServer implements AutoCloseable {
    interface Configuration {
        boolean authorized(String header)throws Exception;
        String model();
        String backend();
    }
    private final ServerSocket listener;
    private final Configuration configuration;
    private final PlusAiEngine engine;
    private final ThreadPoolExecutor clients;
    private final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    static PlusAiServer http(int port,Configuration configuration,PlusAiEngine engine)throws IOException{
        return new PlusAiServer(new ServerSocket(),port,configuration,engine);
    }
    static PlusAiServer https(SSLContext ssl,int port,Configuration configuration,PlusAiEngine engine)throws IOException{
        SSLServerSocket socket=(SSLServerSocket)ssl.getServerSocketFactory().createServerSocket();
        socket.setEnabledProtocols(Arrays.stream(socket.getSupportedProtocols()).filter(p->p.equals("TLSv1.2")||p.equals("TLSv1.3")).toArray(String[]::new));
        return new PlusAiServer(socket,port,configuration,engine);
    }
    private PlusAiServer(ServerSocket listener,int port,Configuration configuration,PlusAiEngine engine)throws IOException{
        this.configuration=configuration;this.engine=engine;
        clients=new ThreadPoolExecutor(0,4,1,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{Thread t=new Thread(r,"vox-local-ai-http");t.setDaemon(true);return t;});
        this.listener=listener;
        // Allow a stopped adapter to restart while its last client connection is in TIME_WAIT.
        try{listener.setReuseAddress(true);listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),port),8);}
        catch(IOException failure){listener.close();clients.shutdown();throw failure;}
    }
    void start(){Thread accept=new Thread(()->{
        while(!closed){try{
            Socket socket=listener.accept();socket.setSoTimeout(5000);sockets.add(socket);
            try{clients.execute(()->serve(socket));}catch(RejectedExecutionException full){sockets.remove(socket);socket.close();}
        }catch(IOException stopped){if(!closed)close();}}
    },"vox-local-ai-listen");accept.setDaemon(true);accept.start();}
    int port(){return listener.getLocalPort();}
    private void serve(Socket socket){
        try(Socket managed=socket){
            if(managed instanceof SSLSocket tls)tls.startHandshake();
            InputStream input=managed.getInputStream();OutputStream output=managed.getOutputStream();
            try{
                String first=line(input,4096);String[] request=first.split(" ",-1);
                if(request.length!=3 || !request[2].equals("HTTP/1.1"))throw new PlusAiProtocol.Failure(400,"invalid_http","HTTP/1.1 is required.");
                Map<String,String> headers=new HashMap<>();int total=first.length();
                while(true){String h=line(input,8192);total+=h.length()+2;if(total>16384)throw new PlusAiProtocol.Failure(431,"headers_too_large","Request headers are too large.");if(h.isEmpty())break;
                    int colon=h.indexOf(':');if(colon<=0)throw new PlusAiProtocol.Failure(400,"invalid_http","Malformed request header.");
                    String name=h.substring(0,colon).toLowerCase(Locale.ROOT),value=h.substring(colon+1).trim();
                    if(!name.matches("[a-z0-9-]+")||headers.put(name,value)!=null)throw new PlusAiProtocol.Failure(400,"invalid_http","Duplicate or malformed request header.");
                }
                String host=headers.getOrDefault("host","").toLowerCase(Locale.ROOT);
                if(!host.equals("127.0.0.1:"+port()) && !host.equals("localhost:"+port()))throw new PlusAiProtocol.Failure(400,"invalid_host","Use the configured loopback address.");
                if(!configuration.authorized(headers.get("authorization")))throw new PlusAiProtocol.Failure(401,"authorization_required","Supply a valid local client API key.");
                if(headers.containsKey("transfer-encoding"))throw new PlusAiProtocol.Failure(400,"invalid_http","Transfer-encoding is not supported.");
                if(request[0].equals("GET") && request[1].equals("/v1/models")){
                    JSONArray data=new JSONArray();String model=configuration.model();
                    if(!model.isEmpty())data.put(new JSONObject().put("id",model).put("object","model").put("owned_by","local-plus-ai"));
                    send(output,200,new JSONObject().put("object","list").put("data",data).toString(),false);return;
                }
                if(!request[0].equals("POST") || !request[1].equals("/v1/chat/completions"))throw new PlusAiProtocol.Failure(404,"not_found","Only /v1/models and /v1/chat/completions are available.");
                String length=headers.get("content-length");
                if(length==null || !length.matches("[0-9]{1,9}"))throw new PlusAiProtocol.Failure(411,"length_required","A bounded Content-Length is required.");
                int bytes=Integer.parseInt(length);if(bytes<2 || bytes>PlusAiProtocol.MAX_BODY)throw new PlusAiProtocol.Failure(413,"body_too_large","Request body exceeds the local adapter limit.");
                if(!headers.getOrDefault("content-type","").toLowerCase(Locale.ROOT).startsWith("application/json"))throw new PlusAiProtocol.Failure(415,"json_required","Content-Type must be application/json.");
                byte[] body=new byte[bytes];int read=0;while(read<bytes){int count=input.read(body,read,bytes-read);if(count<0)throw new EOFException();read+=count;}
                JSONObject json;
                try{json=PlusAiProtocol.decode(body);}catch(Exception malformed){throw new PlusAiProtocol.Failure(400,"invalid_json","Provide a bounded UTF-8 JSON object.");}
                PlusAiProtocol.Request completion=PlusAiProtocol.parse(json,configuration.model());
                Future<JSONObject> work=engine.submit(completion,configuration.backend());
                JSONObject result;
                try{result=work.get(110,TimeUnit.SECONDS);}
                catch(TimeoutException timeout){completion.cancelled.set(true);work.cancel(false);throw new PlusAiProtocol.Failure(504,"request_timeout","Local AI did not finish before the client deadline. An accepted provider operation may still be finishing; it was not retried.");}
                catch(ExecutionException failure){Throwable cause=failure.getCause();if(cause instanceof PlusAiProtocol.Failure)throw (PlusAiProtocol.Failure)cause;throw new PlusAiProtocol.Failure(502,"provider_unavailable","Local AI is unavailable. Check the selected provider and its permissions.");}
                if(completion.stream){
                    // Buffered SSE: provenance is validated before any text is delivered.
                    String text=result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                    String finish=result.getJSONArray("choices").getJSONObject(0).getString("finish_reason");
                    String sse="data: "+PlusAiProtocol.chunk(completion,text,false)+"\n\ndata: "+PlusAiProtocol.chunk(completion,"",finish)+"\n\ndata: [DONE]\n\n";
                    send(output,200,sse,true);
                }else send(output,200,result.toString(),false);
            }catch(PlusAiProtocol.Failure failure){send(output,failure.status,PlusAiProtocol.error(failure).toString(),false);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            catch(Exception unavailable){send(output,500,PlusAiProtocol.error(new PlusAiProtocol.Failure(500,"adapter_error","The local adapter could not complete this request.")).toString(),false);}
        }catch(IOException disconnected){ /* No content, keys or raw errors enter logs. */ }
        finally{sockets.remove(socket);}
    }
    private static String line(InputStream input,int limit)throws IOException,PlusAiProtocol.Failure{
        ByteArrayOutputStream line=new ByteArrayOutputStream();int previous=-1;
        while(line.size()<=limit){int value=input.read();if(value<0)throw new EOFException();
            if(value=='\n'){if(previous!='\r')throw new PlusAiProtocol.Failure(400,"invalid_http","Headers require CRLF line endings.");byte[] bytes=line.toByteArray();return new String(bytes,0,bytes.length-1,StandardCharsets.ISO_8859_1);}
            if(value==0 || (value<32 && value!='\r' && value!='\t'))throw new PlusAiProtocol.Failure(400,"invalid_http","Invalid header byte.");
            line.write(value);previous=value;
        }throw new PlusAiProtocol.Failure(431,"headers_too_large","Request line or header is too long.");
    }
    private static void send(OutputStream output,int status,String body,boolean sse)throws IOException{
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        String header="HTTP/1.1 "+status+" "+(status==200?"OK":"Error")+"\r\nContent-Type: "+(sse?"text/event-stream":"application/json")+"; charset=utf-8\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        output.write(header.getBytes(StandardCharsets.US_ASCII));output.write(bytes);output.flush();
    }
    @Override public void close(){closed=true;try{listener.close();}catch(IOException ignored){}for(Socket socket:sockets)try{socket.close();}catch(IOException ignored){}clients.shutdown();engine.close();}
}
