package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.graphics.Color;
import android.widget.*;
import android.view.View;
import dev.voxvargr.automation.PlusAiSettings.Transport;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Explicit setup actions; refresh never binds a model, polls a server or performs network work. */
final class PlusAiPanel implements AutoCloseable {
    static final int EXPORT=4713, PERMISSION=4712;
    private final Activity activity;
    private final PlusAiSettings settings;
    private final LinearLayout root;
    private final TextView state, configuration;
    private final Button transportButton,exportCa,exportModule,installModule;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->{Thread t=new Thread(r,"vox-local-ai-setup");t.setDaemon(true);return t;});
    private File export;
    PlusAiPanel(Activity activity){
        this.activity=activity;settings=new PlusAiSettings(activity);root=new LinearLayout(activity);root.setOrientation(LinearLayout.VERTICAL);
        text("Use +PLUS AI on this phone with Budgie. Requires Android 14+ and the original +PLUS AI app. Budgie 2.5.0-beta.1 and later support HTTP without root or certificates.");
        state=text("");configuration=text("");
        button("Allow Vox to use +PLUS AI",()->{
            try{PlusAiAndroidBackend.trusted(activity);activity.requestPermissions(new String[]{PlusAiAndroidBackend.PERMISSION},PERMISSION);}catch(Exception unavailable){message(unavailable.getMessage());}
        });
        button("Refresh installed models",()->background(()->{
            if(PlusAiService.running())throw new IOException("Stop the adapter before changing model configuration.");
            PlusAiAndroidBackend provider=new PlusAiAndroidBackend(activity);JSONArray models;
            try{models=provider.models();}finally{provider.release();}
            List<String> ids=new ArrayList<>(),labels=new ArrayList<>();
            for(int i=0;i<models.length();i++){JSONObject model=models.getJSONObject(i);String id=model.optString("id");
                if(model.optBoolean("installed") && id.matches("[A-Za-z0-9._/-]{1,128}")){ids.add(id);labels.add(model.optString("name",id)+"\n"+id);}}
            if(ids.isEmpty())throw new IOException("No verified installed model was reported. Open +PLUS AI and check its model/catalog first.");
            ui(()->new AlertDialog.Builder(activity).setTitle("Choose installed +PLUS AI model").setItems(labels.toArray(new String[0]),(d,w)->{
                if(PlusAiService.running()){message("Stop the adapter before changing the model.");return;}
                settings.selectModel(ids.get(w));refresh();
            }).setNegativeButton("Cancel",null).show());
        }));
        button("Choose CPU or GPU",()->new AlertDialog.Builder(activity).setTitle("Local model backend")
                .setItems(new String[]{"CPU — default","GPU — requires compatible drivers"},(d,w)->{
                    if(PlusAiService.running()){message("Stop the adapter before changing its backend.");return;}
                    settings.prefs().edit().putString("backend",w==0?"cpu":"gpu").apply();refresh();
                }).setNegativeButton("Cancel",null).show());
        transportButton=button("",this::chooseTransport);
        exportCa=button("Export HTTPS certificate for Android",()->new AlertDialog.Builder(activity)
                .setTitle("Export this phone's public CA?")
                .setMessage("For Budgie 2.5.0-beta.1 or later, install this file as a CA certificate in Android Settings. Other apps that trust user certificates can also trust it. Only the public CA is exported. Exporting does not install it.")
                .setPositiveButton("Export certificate",(d,w)->prepareExport(false)).setNegativeButton("Cancel",null).show());
        exportModule=button("Prepare HTTPS trust module",()->new AlertDialog.Builder(activity).setTitle("System trust change — review before installing")
                .setMessage("For older clients that require system trust. The root module contains only this installation's public CA. Installing it makes that CA system-trusted for other apps too. No CA signing key is retained. Install manually and reboot. Disable or remove the module and reboot to revoke trust. Exporting does not install it.")
                .setPositiveButton("Create and export",(d,w)->prepareExport(true)).setNegativeButton("Cancel",null).show());
        installModule=button("Install HTTPS trust with root",()->new AlertDialog.Builder(activity).setTitle("Install Vox's local HTTPS certificate trust?")
                .setMessage("This uses your root manager to install Vox's generated public-CA module. The CA becomes system-trusted for other apps too. Vox keeps only its localhost server key; no CA signing key is retained. A different existing certificate blocks replacement. Reboot manually afterward. Disable/remove the Vox trust module and reboot to revoke. No other modules, SELinux policy or app defaults are changed by Vox.")
                .setPositiveButton("Install with root",(d,w)->background(()->message(PlusAiRootTrust.install(activity))))
                .setNegativeButton("Cancel",null).show());
        button("Create client API key",()->{
            EditText label=new EditText(activity);label.setSingleLine();label.setText("Budgie");
            new AlertDialog.Builder(activity).setTitle("Client label (same label replaces its old key)").setView(label)
                .setPositiveButton("Create",(d,w)->{
                    String clientLabel=label.getText().toString().trim();
                    background(()->{
                    String key=settings.newKey(clientLabel);
                    ui(()->{
                        TextView value=new TextView(activity);value.setText(key);value.setTextIsSelectable(true);value.setPadding(24,16,24,16);
                        new AlertDialog.Builder(activity).setTitle("Save this local API key; it is shown once").setView(value)
                            .setPositiveButton("Copy",(a,b)->{ClipData data=ClipData.newPlainText("Vox local AI API key",key);PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);activity.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(data);})
                            .setNegativeButton("Close",null).show();
                    });
                    });
                }).setNegativeButton("Cancel",null).show();
        });
        button("Enable local AI adapter",()->{
            try{PlusAiAndroidBackend.trusted(activity);if(activity.checkSelfPermission(PlusAiAndroidBackend.PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)throw new IOException("Allow Vox to use +PLUS AI first.");
                if(settings.model().isEmpty())throw new IOException("Choose an installed model first.");
                PlusAiService.enable(activity);refresh();
            }catch(Exception unavailable){message(unavailable.getMessage());}
        });
        button("Stop local AI adapter",()->{PlusAiService.disable(activity);refresh();});
        button("Test selected model locally",()->background(()->{
            JSONObject answer=PlusAiService.test().get(110,TimeUnit.SECONDS);
            String text=answer.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
            message("The selected on-device model returned:\n"+text);
        }));
        button("Show Budgie setup",this::showSetup);
        button("Revoke all client API keys",()->new AlertDialog.Builder(activity).setTitle("Revoke every local client key?").setMessage("New requests will be refused. Already accepted generation can finish.")
                .setPositiveButton("Revoke",(d,w)->{settings.revokeAll();message("Client keys revoked.");}).setNegativeButton("Cancel",null).show());
        button("Refresh adapter status",this::refresh);
        refresh();
    }
    private void chooseTransport(){
        if(PlusAiService.running()){message("Stop the adapter before switching HTTP or HTTPS.");return;}
        new AlertDialog.Builder(activity).setTitle("Connection on this phone")
                .setItems(new String[]{"HTTP — no root or certificate","HTTPS — requires a trusted certificate"},(d,w)->{
                    Transport mode=w==0?Transport.HTTP:Transport.HTTPS;
                    if(mode==settings.transport())return;
                    new AlertDialog.Builder(activity).setTitle("Switch to "+mode+"?")
                            .setMessage((mode==Transport.HTTP
                                    ?"HTTP stays on this phone but cannot verify the server. Only use Budgie cleanup while Vox is listening. Switching leaves installed certificates in place."
                                    :"Budgie needs to trust this phone's Vox certificate. You can install the exported CA in Android Settings without root.")
                                    +"\n\nUpdate the Budgie server address to "+mode.base()+". Your API key and model stay the same.")
                            .setPositiveButton("Use "+mode,(dialog,which)->{
                                if(PlusAiService.running()){message("Stop the adapter before switching.");return;}
                                settings.selectTransport(mode);refresh();
                            }).setNegativeButton("Cancel",null).show();
                }).setNegativeButton("Cancel",null).show();
    }
    private void showSetup(){
        Transport mode=settings.transport();
        String model=settings.model();
        AlertDialog.Builder setup=new AlertDialog.Builder(activity).setTitle("Budgie cleanup")
                .setMessage((mode==Transport.HTTP
                        ?"Use Budgie 2.5.0-beta.1 or later. No root, certificate or reboot required. Use cleanup only while Vox is listening."
                        :"Trust this phone's Vox CA first. Budgie 2.5.0-beta.1 or later accepts the user CA installed in Android Settings. Older versions need system trust.")
                        +"\n\nKeep speech recognition offline. Set AI cleanup to Always and choose Custom (OpenAI-compatible)."
                        +"\n\nServer address\n"+mode.base()+"\n\nModel ID\n"+(model.isEmpty()?"Choose an installed model in Vox first.":model)
                        +"\n\nEnter the client API key from Vox even if Budgie labels it optional.")
                .setPositiveButton("Copy URL",(d,w)->copy("Vox local AI URL",mode.base()))
                .setNegativeButton("Close",null);
        if(!model.isEmpty())setup.setNeutralButton("Copy model ID",(d,w)->copy("Vox model ID",model));
        setup.show();
    }
    private void copy(String label,String value){
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label,value));
    }
    private void prepareExport(boolean module){
        background(()->{
            PlusAiTls tls=new PlusAiTls(activity);
            File file=module?tls.exportTrustModule():tls.exportPublicCa();
            ui(()->{
                export=file;
                activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .setType(module?"application/zip":"application/x-x509-ca-cert")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,file.getName()),EXPORT);
            });
        });
    }
    View view(){return root;}
    void refresh(){
        state.setText(PlusAiService.state());
        Transport mode=settings.transport();
        transportButton.setText(activity.getString(R.string.plus_ai_transport,mode));
        int visible=mode==Transport.HTTPS?View.VISIBLE:View.GONE;
        exportCa.setVisibility(visible);exportModule.setVisibility(visible);installModule.setVisibility(visible);
        String provider="not installed";
        try{android.content.pm.PackageInfo info=activity.getPackageManager().getPackageInfo(PlusAiAndroidBackend.PACKAGE,0);provider=info.versionName+" ("+info.getLongVersionCode()+")";}catch(android.content.pm.PackageManager.NameNotFoundException absent){}
        configuration.setText(activity.getString(R.string.plus_ai_configuration,PlusAiAndroidBackend.PACKAGE,provider,
                mode.base(),settings.model().isEmpty()?"not selected":settings.model(),settings.backend(),
                mode==Transport.HTTP?activity.getString(R.string.plus_ai_http_notice):""));
    }
    void documentResult(int result,Intent data){
        File source=export;export=null;
        if(result!=Activity.RESULT_OK || data==null || data.getData()==null)return;
        Uri destination=data.getData();
        background(()->{if(source==null || !source.isFile())throw new IOException("Export selection was interrupted. Start the export again.");
            byte[] expected;try(InputStream in=new FileInputStream(source)){expected=digest(in);}
            try(InputStream in=new FileInputStream(source);OutputStream out=activity.getContentResolver().openOutputStream(destination,"wt")){if(out==null)throw new IOException("Destination unavailable.");byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}
            byte[] actual;try(InputStream in=activity.getContentResolver().openInputStream(destination)){if(in==null)throw new IOException("Cannot reopen exported module.");actual=digest(in);}
            if(!MessageDigest.isEqual(expected,actual))throw new IOException("Export verification failed.");
            message(source.getName().endsWith(".crt")
                    ?"Public CA exported and checksum verified. In Android Settings, search for Install a certificate, choose CA certificate and select the saved file. Trust has not been tested."
                    :"Public trust module exported and checksum verified. Install manually in your compatible root manager and reboot. No trust or installation check has run yet.");
        });
    }
    private static byte[] digest(InputStream input)throws Exception{MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[8192];long total=0;int n;while((n=input.read(buffer))!=-1){if((total+=n)>1024*1024)throw new IOException("Unexpectedly large module export.");digest.update(buffer,0,n);}return digest.digest();}
    private TextView text(String text){TextView view=new TextView(activity);view.setText(text);view.setTextSize(14);view.setTextColor(Color.parseColor("#BAC4CC"));view.setPadding(0,8,0,8);root.addView(view);return view;}
    private Button button(String title,Runnable action){Button button=new Button(activity);button.setText(title);button.setAllCaps(false);button.setOnClickListener(v->action.run());root.addView(button);return button;}
    private interface Work{void run()throws Exception;}
    private void background(Work action){try{worker.execute(()->{try{action.run();}catch(Exception unavailable){message(unavailable instanceof PlusAiProtocol.Failure || unavailable instanceof IOException?unavailable.getMessage():"Setup could not finish. Check the provider, permission and installed model.");}});}catch(RejectedExecutionException busy){message("Wait for the current setup action to finish.");}}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())action.run();});}
    private void message(String text){ui(()->new AlertDialog.Builder(activity).setTitle("+plus AI").setMessage(text).setPositiveButton("OK",null).show());}
    @Override public void close(){worker.shutdown();}
}
