package dev.voxvargr.automation;

import org.junit.*;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import static org.junit.Assert.*;

/** Real HTTP and HTTPS sockets with the same synthetic model backend. */
@RunWith(Parameterized.class)
public final class PlusAiHttpTest {
    @Parameterized.Parameters(name="{0}")
    public static Object[] modes(){return PlusAiSettings.Transport.values();}
    @Parameterized.Parameter public PlusAiSettings.Transport mode;
    private static KeyStore identity;
    private SSLContext client;
    private PlusAiServer server;
    private final AtomicInteger generated=new AtomicInteger();
    @BeforeClass public static void certificate()throws Exception{identity=PlusAiTls.create();}
    @Before public void setup()throws Exception{
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(identity,new char[0]);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(km.getKeyManagers(),null,null);
        KeyStore trusted=KeyStore.getInstance(KeyStore.getDefaultType());trusted.load(null,null);trusted.setCertificateEntry("fixture",identity.getCertificateChain("localhost")[1]);
        TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trusted);
        client=SSLContext.getInstance("TLS");client.init(null,tm.getTrustManagers(),null);
        PlusAiEngine engine=new PlusAiEngine(new PlusAiEngine.Backend(){
            public JSONObject generate(PlusAiProtocol.Request r,String backend)throws Exception{generated.incrementAndGet();return new JSONObject().put("model",r.model).put("text","Hello, snow 雪.");}
            public boolean release(){return true;}
        },20);
        PlusAiServer.Configuration config=new PlusAiServer.Configuration(){
            public boolean authorized(String header){return "Bearer fixture-key".equals(header);}
            public String model(){return "fixture-model";}
            public String backend(){return "cpu";}
        };
        server=mode==PlusAiSettings.Transport.HTTP?PlusAiServer.http(0,config,engine):PlusAiServer.https(ssl,0,config,engine);
        server.start();
    }
    @After public void teardown(){server.close();}
    private JSONObject body()throws Exception{return new JSONObject().put("model","fixture-model").put("temperature",0.0).put("messages",new JSONArray()
            .put(new JSONObject().put("role","system").put("content","Fix punctuation."))
            .put(new JSONObject().put("role","user").put("content","hello snow")));}
    private String exchange(String method,String path,String key,JSONObject body,int status)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(new URL(mode.base()).getProtocol(),"127.0.0.1",server.port(),path).openConnection(Proxy.NO_PROXY);
        if(c instanceof HttpsURLConnection https)https.setSSLSocketFactory(client.getSocketFactory());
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
    @Test public void transportSelectionPreservesExistingHttpsAndNeverFallsBackOnInvalidSettings(){
        assertEquals(PlusAiSettings.Transport.HTTP,PlusAiSettings.Transport.resolve(null,false));
        assertEquals(PlusAiSettings.Transport.HTTPS,PlusAiSettings.Transport.resolve(null,true));
        assertEquals(PlusAiSettings.Transport.HTTPS,PlusAiSettings.Transport.resolve("unknown",false));
        assertEquals(mode,PlusAiSettings.Transport.resolve(mode.name(),true));
        assertEquals(mode,PlusAiSettings.Transport.resolve(mode.name(),false));
        assertEquals((mode==PlusAiSettings.Transport.HTTP?"http":"https")+"://127.0.0.1:8768/v1",mode.base());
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
    @Test public void listenerNeverNegotiatesTheOtherTransport()throws Exception{
        if(mode==PlusAiSettings.Transport.HTTPS){
            try(Socket socket=new Socket("127.0.0.1",server.port())){
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(("GET /v1/models HTTP/1.1\r\nHost: 127.0.0.1:"+server.port()+"\r\nAuthorization: Bearer fixture-key\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                try{assertNotEquals('H',socket.getInputStream().read());}catch(SocketException reset){/* TLS refused plaintext. */}
            }
        }
        HttpsURLConnection c=(HttpsURLConnection)new URL("https://127.0.0.1:"+server.port()+"/v1/models").openConnection(Proxy.NO_PROXY);
        if(mode==PlusAiSettings.Transport.HTTP)c.setSSLSocketFactory(client.getSocketFactory());
        c.setConnectTimeout(3000);c.setReadTimeout(3000);try{c.getResponseCode();fail("Unexpected trusted TLS connection");}catch(SSLException expected){}finally{c.disconnect();}
        assertEquals(0,generated.get());
    }
    @Test public void certificateHasOnlyLoopbackServerNamesAndNoRetainedCaSigningKey()throws Exception{
        assertEquals(1,identity.size());X509Certificate leaf=(X509Certificate)identity.getCertificate("localhost");
        assertEquals(-1,leaf.getBasicConstraints());assertEquals(2,leaf.getSubjectAlternativeNames().size());
        assertEquals("127.0.0.1",leaf.getSubjectAlternativeNames().stream().filter(x->x.get(0).equals(7)).findFirst().get().get(1));
        assertTrue(PlusAiTls.oldSubjectHash((X509Certificate)identity.getCertificateChain("localhost")[1]).matches("[0-9a-f]{8}"));
    }
    @Test public void duplicateLengthsAndForeignHostAreRefused()throws Exception{
        for(String header:new String[]{"Host: attacker.example\r\n", "Host: 127.0.0.1:"+server.port()+"\r\nContent-Length: 2\r\nContent-Length: 3\r\n"}){
            try(Socket socket=mode==PlusAiSettings.Transport.HTTP?new Socket("127.0.0.1",server.port()):client.getSocketFactory().createSocket("127.0.0.1",server.port())){
                socket.setSoTimeout(3000);if(socket instanceof SSLSocket tls)tls.startHandshake();
                socket.getOutputStream().write(("POST /v1/chat/completions HTTP/1.1\r\n"+header+"Authorization: Bearer fixture-key\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                BufferedReader reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII));assertTrue(reader.readLine().contains(" 400 "));
            }
        }assertEquals(0,generated.get());
    }
}
