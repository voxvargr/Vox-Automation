package dev.voxvargr.automation;

import android.content.Context;
import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.zip.*;
import javax.net.ssl.*;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.*;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** Per-install localhost identity. CA signing key is discarded; no common/private key ships in APK/module. */
final class PlusAiTls {
    private final Context context;
    private final File directory;
    private static File identityDirectory(Context context){return new File(context.getNoBackupFilesDir(),"plus-ai-tls");}
    static boolean hasIdentityDirectory(Context context){return identityDirectory(context).exists();}
    PlusAiTls(Context context){this.context=context.getApplicationContext();directory=identityDirectory(this.context);}
    synchronized SSLContext serverContext()throws Exception{
        KeyStore keys=keys();KeyManagerFactory managers=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        char[] password=password();try{managers.init(keys,password);}finally{Arrays.fill(password,'\0');}
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(managers.getKeyManagers(),null,new SecureRandom());return ssl;
    }
    synchronized X509Certificate certificate()throws Exception{return (X509Certificate)keys().getCertificateChain("localhost")[1];}
    synchronized File exportPublicCa()throws Exception{
        File out=new File(context.getCacheDir(),"vox-plus-ai-local-ca.crt");
        try(OutputStream stream=new FileOutputStream(out)){stream.write(certificate().getEncoded());}
        return out;
    }
    synchronized String certificateFileName()throws Exception{
        X509Certificate cert=certificate();String prefix=oldSubjectHash(cert);
        for(int index=0;index<10;index++){
            String name=prefix+"."+index;boolean different=false;
            for(String store:new String[]{"/apex/com.android.conscrypt/cacerts","/system/etc/security/cacerts"}){
                File existing=new File(store,name);if(!existing.exists())continue;
                try(InputStream input=new FileInputStream(existing)){
                    java.security.cert.Certificate old=java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(input);
                    different|=!MessageDigest.isEqual(cert.getEncoded(),old.getEncoded());
                }
            }
            if(!different)return name;
        }throw new IOException("No safe certificate-store filename was available; existing trust was not replaced.");
    }
    private char[] password()throws Exception{
        byte[] bytes=new SecureVault(context).read("plus-ai-tls-password");
        if(bytes==null)throw new IOException("Local TLS identity is incomplete; explicit identity recovery is required.");
        try{return new String(bytes,StandardCharsets.US_ASCII).toCharArray();}finally{Arrays.fill(bytes,(byte)0);}
    }
    private KeyStore keys()throws Exception{
        File file=new File(directory,"identity.p12");SecureVault vault=new SecureVault(context);
        if(!file.isFile()){
            if(vault.read("plus-ai-tls-password")!=null || directory.exists())throw new IOException("Incomplete local TLS identity; do not replace trusted identity silently.");
            if(!directory.mkdirs())throw new IOException("Private TLS directory unavailable.");
            KeyStore generated=create();
            byte[] random=new byte[32];new SecureRandom().nextBytes(random);
            char[] password=Base64.getUrlEncoder().withoutPadding().encodeToString(random).toCharArray();Arrays.fill(random,(byte)0);
            File partial=new File(directory,"identity.partial");
            try{
                // The in-memory store is repassworded before private publication.
                Key key=generated.getKey("localhost",new char[0]);
                java.security.cert.Certificate[] chain=generated.getCertificateChain("localhost");
                generated.setKeyEntry("localhost",key,password,chain);
                try(FileOutputStream output=new FileOutputStream(partial)){generated.store(output,password);output.getFD().sync();}
                vault.write("plus-ai-tls-password",new String(password).getBytes(StandardCharsets.US_ASCII));
                if(!partial.renameTo(file))throw new IOException("TLS identity could not be published.");
            }finally{Arrays.fill(password,'\0');}
        }
        KeyStore store=KeyStore.getInstance("PKCS12");char[] password=password();
        try(InputStream input=new FileInputStream(file)){store.load(input,password);}finally{Arrays.fill(password,'\0');}
        ((X509Certificate)store.getCertificate("localhost")).checkValidity();return store;
    }
    static KeyStore create()throws Exception{
        KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);
        KeyPair ca=generator.generateKeyPair(),server=generator.generateKeyPair();SecureRandom random=new SecureRandom();
        Date before=new Date(System.currentTimeMillis()-86_400_000L), after=new Date(System.currentTimeMillis()+365L*86_400_000L);
        X500Name caName=new X500Name("CN=Vox Local AI "+UUID.randomUUID());
        JcaX509v3CertificateBuilder caBuilder=new JcaX509v3CertificateBuilder(caName,new BigInteger(150,random),before,after,caName,ca.getPublic());
        caBuilder.addExtension(Extension.basicConstraints,true,new BasicConstraints(0));
        caBuilder.addExtension(Extension.keyUsage,true,new KeyUsage(KeyUsage.keyCertSign|KeyUsage.cRLSign));
        X509Certificate caCert=new JcaX509CertificateConverter().getCertificate(caBuilder.build(new JcaContentSignerBuilder("SHA256withRSA").build(ca.getPrivate())));
        JcaX509v3CertificateBuilder leaf=new JcaX509v3CertificateBuilder(caName,new BigInteger(150,random),before,after,new X500Name("CN=localhost"),server.getPublic());
        leaf.addExtension(Extension.basicConstraints,true,new BasicConstraints(false));
        leaf.addExtension(Extension.keyUsage,true,new KeyUsage(KeyUsage.digitalSignature|KeyUsage.keyEncipherment));
        leaf.addExtension(Extension.extendedKeyUsage,false,new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        leaf.addExtension(Extension.subjectAlternativeName,false,new GeneralNames(new GeneralName[]{new GeneralName(GeneralName.iPAddress,"127.0.0.1"),new GeneralName(GeneralName.dNSName,"localhost")}));
        X509Certificate leafCert=new JcaX509CertificateConverter().getCertificate(leaf.build(new JcaContentSignerBuilder("SHA256withRSA").build(ca.getPrivate())));
        leafCert.verify(caCert.getPublicKey());
        KeyStore result=KeyStore.getInstance("PKCS12");result.load(null,null);result.setKeyEntry("localhost",server.getPrivate(),new char[0],new java.security.cert.Certificate[]{leafCert,caCert});return result;
    }
    static String oldSubjectHash(X509Certificate cert)throws Exception{
        byte[] hash=MessageDigest.getInstance("MD5").digest(cert.getSubjectX500Principal().getEncoded());
        return String.format(Locale.ROOT,"%02x%02x%02x%02x",hash[3]&255,hash[2]&255,hash[1]&255,hash[0]&255);
    }
    synchronized File exportTrustModule()throws Exception{
        X509Certificate cert=certificate();String name=certificateFileName();
        File out=new File(context.getCacheDir(),"vox-plus-ai-local-trust.zip");
        String script="#!/system/bin/sh\nMODDIR=${0%/*}\n[ -f \"$MODDIR/disable\" ] && exit 0\n"
            +"n=0; while [ \"$(getprop sys.boot_completed)\" != 1 ] && [ $n -lt 120 ]; do sleep 1; n=$((n+1)); done\n"
            +"APEX=/apex/com.android.conscrypt/cacerts\n[ -d \"$APEX\" ] || exit 0\n"
            +"BOOT=$(cat /proc/sys/kernel/random/boot_id)\ncase \"$BOOT\" in ''|*[!0-9a-f-]*) exit 1;; esac\n"
            +"MERGED=\"$MODDIR/.merged-$BOOT\"\n"
            +"[ ! -L \"$MERGED\" ] || exit 1\nLOCK=\"$MODDIR/.activate-$BOOT\"\nmkdir \"$LOCK\" || exit 1\ntrap 'rmdir \"$LOCK\"' EXIT\n"
            +"if [ ! -d \"$MERGED\" ]; then\nSTAGING=$(mktemp -d \"$MODDIR/.preparing-XXXXXXXX\") || exit 1\n"
            +"cp -af \"$APEX/.\" \"$STAGING/\" || exit 1\n"
            +"cp -af \"$MODDIR/system/etc/security/cacerts/.\" \"$STAGING/\" || exit 1\n"
            +"chmod 755 \"$STAGING\"; chmod 644 \"$STAGING\"/*; chown -R 0:0 \"$STAGING\"; chcon -R u:object_r:system_file:s0 \"$STAGING\" || exit 1\nmv \"$STAGING\" \"$MERGED\" || exit 1\nfi\n"
            +"for old in \"$MODDIR\"/.merged-*; do suffix=${old##*/.merged-}; [ ${#suffix} = 36 ] || continue; case \"$suffix\" in *[!0-9a-f-]*) continue;; esac; [ \"$old\" = \"$MERGED\" ] || [ -L \"$old\" ] || [ ! -d \"$old\" ] || rm -rf \"$old\"; done\n"
            +"mount --bind \"$MERGED\" \"$APEX\" || exit 1\n"
            +"for p in $(pidof zygote64 zygote); do nsenter -t \"$p\" -m -- mount --bind \"$MERGED\" \"$APEX\" || exit 1; done\n"
            +"echo 'Local AI CA mounted. Open Budgie after this step; no trust test is implied.' > \"$MODDIR/trust-status.txt\"\n";
        String pem="-----BEGIN CERTIFICATE-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(cert.getEncoded())+"\n-----END CERTIFICATE-----\n";
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(out))){
            entry(zip,"module.prop","id=vox_plus_ai_local_trust\nname=Vox Local AI HTTPS trust\nversion=1.0\nversionCode=1\nauthor=Vox\ndescription=Per-install public CA for local AI; no private key. Reboot after disable/remove.\n".getBytes(StandardCharsets.UTF_8));
            entry(zip,"system/etc/security/cacerts/"+name,pem.getBytes(StandardCharsets.US_ASCII));
            entry(zip,"service.sh",script.getBytes(StandardCharsets.UTF_8));
            entry(zip,"customize.sh","#!/system/bin/sh\nset_perm_recursive \"$MODPATH\" 0 0 0755 0644\nset_perm \"$MODPATH/service.sh\" 0 0 0755\nui_print 'Adds a per-install system trust anchor. Reboot, then enable Vox local AI.'\nui_print 'Disable/remove this module and reboot to revoke trust.'\n".getBytes(StandardCharsets.UTF_8));
            entry(zip,"README.txt","This public CA is trusted by Android apps using the system trust store, not only Budgie. No CA signing key is retained by Vox; the server key stays in private no-backup storage. Install only for this Vox installation. Disable/remove module and reboot to revoke. Android 14+ requires mount-namespace support (nsenter); inspect trust-status.txt and test stock Budgie. No trust verification or ROM compatibility is claimed by a successful ZIP export.\n".getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }
    private static void entry(ZipOutputStream zip,String name,byte[] bytes)throws IOException{zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();}
}
