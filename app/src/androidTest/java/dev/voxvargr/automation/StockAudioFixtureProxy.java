package dev.voxvargr.automation;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only ASR stub for an ARM-only stock APK whose ONNX loader crashes under x86 translation.
 * All cleanup/model requests are forwarded, with TLS validation, to the actual Vox adapter.
 * This is not local speech-recognition or real-LLM acceptance evidence.
 */
final class StockAudioFixtureProxy implements AutoCloseable {
    final AtomicInteger transcriptions=new AtomicInteger();
    private final SSLContext tls;
    private final SSLServerSocket server;
    private volatile boolean closed;
    StockAudioFixtureProxy(SSLContext tls)throws Exception{
        this.tls=tls;server=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket(8769,4,InetAddress.getByName("127.0.0.1"));
        Thread accept=new Thread(()->{while(!closed)try{Socket socket=server.accept();Thread client=new Thread(()->handle((SSLSocket)socket),"stock-asr-fixture");client.setDaemon(true);client.start();}catch(IOException stopped){break;}},"stock-fixture-listen");accept.setDaemon(true);accept.start();
    }
    private void handle(SSLSocket client){
        try(SSLSocket socket=client){socket.setSoTimeout(15000);socket.startHandshake();InputStream in=socket.getInputStream();OutputStream out=socket.getOutputStream();
            String first=line(in);List<String> headers=new ArrayList<>();String authorization="";int length=0,total=first.length();
            while(true){String header=line(in);if(header.isEmpty())break;if((total+=header.length())>16384)throw new IOException();headers.add(header);
                if(header.toLowerCase(Locale.ROOT).startsWith("content-length:"))length=Integer.parseInt(header.substring(15).trim());
                if(header.toLowerCase(Locale.ROOT).startsWith("authorization:"))authorization=header.substring(14).trim();}
            if(!authorization.equals("Bearer stock-budgie-fixture-only") || length<0 || length>4*1024*1024)throw new IOException("Fixture request refused");
            byte[] body=new byte[length];int offset=0;while(offset<length){int n=in.read(body,offset,length-offset);if(n<0)throw new EOFException();offset+=n;}
            if(first.startsWith("POST /v1/audio/transcriptions ")){
                transcriptions.incrementAndGet();byte[] answer="{\"text\":\"hello world this is a private local cleanup test please fix the punctuation\"}".getBytes(StandardCharsets.UTF_8);
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "+answer.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.write(answer);out.flush();
            }else{
                try(SSLSocket upstream=(SSLSocket)tls.getSocketFactory().createSocket("127.0.0.1",8768)){
                    SSLParameters parameters=upstream.getSSLParameters();parameters.setEndpointIdentificationAlgorithm("HTTPS");upstream.setSSLParameters(parameters);upstream.setSoTimeout(10000);upstream.startHandshake();
                    OutputStream request=upstream.getOutputStream();request.write((first+"\r\nHost: 127.0.0.1:8768\r\nConnection: close\r\n").getBytes(StandardCharsets.US_ASCII));
                    for(String header:headers){String lower=header.toLowerCase(Locale.ROOT);if(!lower.startsWith("host:")&&!lower.startsWith("connection:"))request.write((header+"\r\n").getBytes(StandardCharsets.US_ASCII));}
                    request.write("\r\n".getBytes(StandardCharsets.US_ASCII));request.write(body);request.flush();
                    byte[] buffer=new byte[8192];int count;while((count=upstream.getInputStream().read(buffer))!=-1)out.write(buffer,0,count);out.flush();
                }
            }
        }catch(Exception failure){android.util.Log.w("StockAudioFixture","Test proxy failed: "+failure.getClass().getSimpleName());}
    }
    private static String line(InputStream in)throws IOException{ByteArrayOutputStream bytes=new ByteArrayOutputStream();int value;while((value=in.read())!=-1){if(value=='\n')return bytes.toString("ISO-8859-1").replace("\r","");if(bytes.size()>8192)throw new IOException();bytes.write(value);}throw new EOFException();}
    @Override public void close(){closed=true;try{server.close();}catch(IOException ignored){}}
}
