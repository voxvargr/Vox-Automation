package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.graphics.Color;
import android.widget.*;
import android.view.View;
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
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->{Thread t=new Thread(r,"vox-local-ai-setup");t.setDaemon(true);return t;});
    private File export;
    PlusAiPanel(Activity activity){
        this.activity=activity;settings=new PlusAiSettings(activity);root=new LinearLayout(activity);root.setOrientation(LinearLayout.VERTICAL);
        text("Use +PLUS AI's local models from stock Budgie and compatible apps. Optional; Android 14+ and the original +PLUS AI app are required. No PC, VPN or Tailscale connection is used.");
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
                settings.prefs().edit().putString("model",ids.get(w)).apply();refresh();
            }).setNegativeButton("Cancel",null).show());
        }));
        button("Choose CPU or GPU",()->new AlertDialog.Builder(activity).setTitle("Local model backend")
                .setItems(new String[]{"CPU — default","GPU — requires compatible drivers"},(d,w)->{
                    if(PlusAiService.running()){message("Stop the adapter before changing its backend.");return;}
                    settings.prefs().edit().putString("backend",w==0?"cpu":"gpu").apply();refresh();
                }).setNegativeButton("Cancel",null).show());
        button("Prepare HTTPS trust module",()->new AlertDialog.Builder(activity).setTitle("System trust change — review before installing")
                .setMessage("Stock Budgie requires HTTPS trusted by Android. This creates a unique local certificate and exports a root-manager module containing only its public CA. Installing it makes that CA system-trusted for other apps too. No CA signing key is retained. Install manually, reboot, then open Budgie. Disable/remove the module and reboot to revoke trust. Export alone does not install or verify anything.")
                .setPositiveButton("Create and export",(d,w)->background(()->{
                    export=new PlusAiTls(activity).exportTrustModule();
                    ui(()->activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"vox-plus-ai-local-trust.zip"),EXPORT));
                })).setNegativeButton("Cancel",null).show());
        button("Install HTTPS trust with root",()->new AlertDialog.Builder(activity).setTitle("Install Vox's local HTTPS certificate trust?")
                .setMessage("This uses your root manager to install Vox's generated public-CA module. The CA becomes system-trusted for other apps too. Vox keeps only its localhost server key; no CA signing key is retained. A different existing certificate blocks replacement. Reboot manually afterward. Disable/remove the Vox trust module and reboot to revoke. No other modules, SELinux policy or app defaults are changed by Vox.")
                .setPositiveButton("Install with root",(d,w)->background(()->message(PlusAiRootTrust.install(activity))))
                .setNegativeButton("Cancel",null).show());
        button("Create client API key",()->{
            EditText label=new EditText(activity);label.setSingleLine();label.setText("Budgie");
            new AlertDialog.Builder(activity).setTitle("Client label (same label replaces its old key)").setView(label)
                .setPositiveButton("Create",(d,w)->background(()->{
                    String key=settings.newKey(label.getText().toString().trim());
                    ui(()->{
                        TextView value=new TextView(activity);value.setText(key);value.setTextIsSelectable(true);value.setPadding(24,16,24,16);
                        new AlertDialog.Builder(activity).setTitle("Save this local API key; it is shown once").setView(value)
                            .setPositiveButton("Copy",(a,b)->{ClipData data=ClipData.newPlainText("Vox local AI API key",key);PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);activity.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(data);})
                            .setNegativeButton("Close",null).show();
                    });
                })).setNegativeButton("Cancel",null).show();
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
        button("Show Budgie setup",()->message("Speech to text: Offline.\nAI cleanup provider: Custom (OpenAI-compatible).\nServer address: "+PlusAiSettings.BASE+"\nModel ID: "+settings.model()+"\nAPI key: create one labeled Budgie above.\nInstall this Vox installation's HTTPS trust module and reboot first. No cloud fallback is configured by Vox.\n\nThe queue holds at most five jobs. With no queued work, Vox releases its +PLUS AI model lease 30 seconds after the last job finishes. Other apps may retain their own leases."));
        button("Revoke all client API keys",()->new AlertDialog.Builder(activity).setTitle("Revoke every local client key?").setMessage("New requests will be refused. Already accepted generation can finish.")
                .setPositiveButton("Revoke",(d,w)->{settings.revokeAll();message("Client keys revoked.");}).setNegativeButton("Cancel",null).show());
        button("Refresh adapter status",this::refresh);
        refresh();
    }
    View view(){return root;}
    void refresh(){
        state.setText(PlusAiService.state());
        String provider="not installed";
        try{android.content.pm.PackageInfo info=activity.getPackageManager().getPackageInfo(PlusAiAndroidBackend.PACKAGE,0);provider=info.versionName+" ("+info.getLongVersionCode()+")";}catch(android.content.pm.PackageManager.NameNotFoundException absent){}
        configuration.setText("Provider: "+PlusAiAndroidBackend.PACKAGE+" — "+provider+"\nLocal API: "+PlusAiSettings.BASE+"\nModel: "+(settings.model().isEmpty()?"not selected":settings.model())+"\nBackend: "+settings.backend()+"\nEmpty queue release: 30 seconds. Listener can remain available without a loaded model. No automatic start after reboot.");
    }
    void documentResult(int result,Intent data){
        if(result!=Activity.RESULT_OK || data==null || data.getData()==null)return;
        File source=export;Uri destination=data.getData();
        background(()->{if(source==null || !source.isFile())throw new IOException("Export selection was interrupted. Prepare the module again.");
            byte[] expected;try(InputStream in=new FileInputStream(source)){expected=digest(in);}
            try(InputStream in=new FileInputStream(source);OutputStream out=activity.getContentResolver().openOutputStream(destination,"wt")){if(out==null)throw new IOException("Destination unavailable.");byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}
            byte[] actual;try(InputStream in=activity.getContentResolver().openInputStream(destination)){if(in==null)throw new IOException("Cannot reopen exported module.");actual=digest(in);}
            if(!MessageDigest.isEqual(expected,actual))throw new IOException("Export verification failed.");
            message("Public trust module exported and checksum verified. Install manually in your compatible root manager and reboot. No trust or installation check has run yet.");
        });
    }
    private static byte[] digest(InputStream input)throws Exception{MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[8192];long total=0;int n;while((n=input.read(buffer))!=-1){if((total+=n)>1024*1024)throw new IOException("Unexpectedly large module export.");digest.update(buffer,0,n);}return digest.digest();}
    private TextView text(String text){TextView view=new TextView(activity);view.setText(text);view.setTextSize(14);view.setTextColor(Color.parseColor("#BAC4CC"));view.setPadding(0,8,0,8);root.addView(view);return view;}
    private void button(String title,Runnable action){Button button=new Button(activity);button.setText(title);button.setAllCaps(false);button.setOnClickListener(v->action.run());root.addView(button);}
    private interface Work{void run()throws Exception;}
    private void background(Work action){try{worker.execute(()->{try{action.run();}catch(Exception unavailable){message(unavailable instanceof PlusAiProtocol.Failure || unavailable instanceof IOException?unavailable.getMessage():"Setup could not finish. Check the provider, permission, model/catalog and HTTPS identity; no successful operation was recorded.");}});}catch(RejectedExecutionException busy){message("Wait for the current setup action to finish.");}}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())action.run();});}
    private void message(String text){ui(()->new AlertDialog.Builder(activity).setTitle("+plus AI").setMessage(text).setPositiveButton("OK",null).show());}
    @Override public void close(){worker.shutdown();}
}
