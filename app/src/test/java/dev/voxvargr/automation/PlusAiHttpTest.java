package dev.voxvargr.automation;

import org.junit.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import static org.junit.Assert.*;

/** Real HTTP sockets with a synthetic model backend. */
public final class PlusAiHttpTest {
    private PlusAiServer server;
    private final AtomicInteger generated=new AtomicInteger();
    @Before public void setup()throws Exception{
        PlusAiEngine engine=new PlusAiEngine(new PlusAiEngine.Backend(){
            public JSONObject generate(PlusAiProtocol.Request r,String backend)throws Exception{generated.incrementAndGet();return new JSONObject().put("model",r.model).put("text","Hello, snow 雪.");}
            public boolean release(){return true;}
        },20);
        PlusAiServer.Configuration config=new PlusAiServer.Configuration(){
            public boolean authorized(String header){return "Bearer fixture-key".equals(header);}
            public String model(){return "fixture-model";}
            public String backend(){return "cpu";}
        };
        server=new PlusAiServer(0,config,engine);
        server.start();
    }
    @After public void teardown(){server.close();}
    private JSONObject body()throws Exception{return new JSONObject().put("model","fixture-model").put("temperature",0.0).put("messages",new JSONArray()
            .put(new JSONObject().put("role","system").put("content","Fix punctuation."))
            .put(new JSONObject().put("role","user").put("content","hello snow")));}
    private String exchange(String method,String path,String key,JSONObject body,int status)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("http","127.0.0.1",server.port(),path).openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(3000);c.setReadTimeout(3000);c.setRequestMethod(method);
        if(key!=null)c.setRequestProperty("Authorization",key);
        if(body!=null){c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);c.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=c.getOutputStream()){out.write(bytes);}}
        try{assertEquals(status,c.getResponseCode());try(InputStream in=status>=400?c.getErrorStream():c.getInputStream()){return in==null?"":new String(in.readAllBytes(),StandardCharsets.UTF_8);}}
        finally{c.disconnect();}
    }
    @Test public void modelsAndBudgieStyleCleanupRequireBearerKey()throws Exception{
        JSONObject list=new JSONObject(exchange("GET","/v1/models","Bearer fixture-key",null,200));assertEquals("fixture-model",list.getJSONArray("data").getJSONObject(0).getString("id"));
        JSONObject answer=new JSONObject(exchange("POST","/v1/chat/completions","Bearer fixture-key",body(),200));assertEquals("Hello, snow 雪.",answer.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"));assertEquals(1,generated.get());
    }
    @Test public void budgieAddressIsLoopbackHttpOnly(){
        assertEquals("http://127.0.0.1:8768/v1",PlusAiSettings.BASE);
    }
    @Test public void missingWrongKeysAndUnsupportedRoutesNeverGenerate()throws Exception{
        exchange("GET","/v1/models",null,null,401);exchange("POST","/v1/chat/completions","Bearer wrong",body(),401);
        exchange("POST","/v1/audio/transcriptions","Bearer fixture-key",body(),404);assertEquals(0,generated.get());
    }
    @Test public void wrongModelAndUnsupportedRequestFailWithoutInference()throws Exception{
        exchange("POST","/v1/chat/completions","Bearer fixture-key",body().put("model","wrong"),404);
        exchange("POST","/v1/chat/completions","Bearer fixture-key",body().put("tools",new JSONArray()),400);assertEquals(0,generated.get());
    }
    @Test public void sseHasTerminalMarkerAndOnlyVerifiedAnswerText()throws Exception{
        String result=exchange("POST","/v1/chat/completions","Bearer fixture-key",body().put("stream",true),200);
        assertTrue(result.contains("Hello, snow 雪."));assertTrue(result.endsWith("data: [DONE]\n\n"));assertFalse(result.contains("thought"));
    }
    @Test public void tlsHandshakeIsRefusedBeforeGeneration()throws Exception{
        try(SSLSocket socket=(SSLSocket)SSLSocketFactory.getDefault().createSocket("127.0.0.1",server.port())){
            socket.setSoTimeout(3000);
            try{socket.startHandshake();fail("Unexpected TLS handshake");}
            catch(SSLException | SocketException expected){/* HTTP only. */}
        }
        assertEquals(0,generated.get());
    }
    @Test public void rejectsMissingKeysEvenForValidCleanup()throws Exception{
        exchange("POST","/v1/chat/completions",null,body(),401);
        assertEquals(0,generated.get());
    }
    @Test public void duplicateLengthsAndForeignHostAreRefused()throws Exception{
        for(String header:new String[]{"Host: attacker.example\r\n", "Host: 127.0.0.1:"+server.port()+"\r\nContent-Length: 2\r\nContent-Length: 3\r\n"}){
            try(Socket socket=new Socket("127.0.0.1",server.port())){
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(("POST /v1/chat/completions HTTP/1.1\r\n"+header+"Authorization: Bearer fixture-key\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                BufferedReader reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII));assertTrue(reader.readLine().contains(" 400 "));
            }
        }assertEquals(0,generated.get());
    }
}
