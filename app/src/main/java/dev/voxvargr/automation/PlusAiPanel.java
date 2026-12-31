package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.os.*;
import android.graphics.Color;
import android.widget.*;
import android.view.View;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Explicit setup actions; refresh never binds a model, polls a server or performs network work. */
final class PlusAiPanel implements AutoCloseable {
    static final int PERMISSION=4712;
    private final Activity activity;
    private final PlusAiSettings settings;
    private final LinearLayout root;
    private final TextView state, configuration;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->{Thread t=new Thread(r,"vox-local-ai-setup");t.setDaemon(true);return t;});
    PlusAiPanel(Activity activity){
        this.activity=activity;settings=new PlusAiSettings(activity);root=new LinearLayout(activity);root.setOrientation(LinearLayout.VERTICAL);
        button("Phone+ health and recovery",()->activity.startActivity(new Intent(activity,PhonePlusActivity.class)));
        text("Use +PLUS AI with Budgie 2.5.0-beta.1 or later on this phone. Requires Android 14+ and the original +PLUS AI app. Choose a model and create a new client API key before connecting.");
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
    private void showSetup(){
        String model=settings.model();
        AlertDialog.Builder setup=new AlertDialog.Builder(activity).setTitle("Budgie cleanup")
                .setMessage("Keep speech recognition offline. In AI services → Custom server, enter the address and a new Vox client API key. Replace any old key saved in Budgie."
                        +"\n\nServer address\n"+PlusAiSettings.BASE+"\n\nModel ID\n"+(model.isEmpty()?"Choose an installed model in Vox first.":model)
                        +"\n\nUnder Cleanup, choose Always and Custom (OpenAI-compatible). Use cleanup only while Vox is listening.")
                .setPositiveButton("Copy URL",(d,w)->copy("Vox local AI URL",PlusAiSettings.BASE))
                .setNegativeButton("Close",null);
        if(!model.isEmpty())setup.setNeutralButton("Copy model ID",(d,w)->copy("Vox model ID",model));
        setup.show();
    }
    private void copy(String label,String value){
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label,value));
    }
    View view(){return root;}
    void refresh(){
        state.setText(PlusAiLegacyCleanup.complete(settings.prefs())?PlusAiService.state():
                "Old +plus AI files could not be removed. Vox will retry on next launch. Old API keys are invalid.");
        String provider="not installed";
        try{android.content.pm.PackageInfo info=activity.getPackageManager().getPackageInfo(PlusAiAndroidBackend.PACKAGE,0);provider=info.versionName+" ("+info.getLongVersionCode()+")";}catch(android.content.pm.PackageManager.NameNotFoundException absent){}
        configuration.setText(activity.getString(R.string.plus_ai_configuration,PlusAiAndroidBackend.PACKAGE,provider,
                PlusAiSettings.BASE,settings.model().isEmpty()?"not selected":settings.model(),settings.backend()));
    }
    private TextView text(String text){TextView view=new TextView(activity);view.setText(text);view.setTextSize(14);view.setTextColor(Color.parseColor("#BAC4CC"));view.setPadding(0,8,0,8);root.addView(view);return view;}
    private void button(String title,Runnable action){Button button=new Button(activity);button.setText(title);button.setAllCaps(false);button.setOnClickListener(v->action.run());root.addView(button);}
    private interface Work{void run()throws Exception;}
    private void background(Work action){try{worker.execute(()->{try{action.run();}catch(Exception unavailable){message(unavailable instanceof PlusAiProtocol.Failure || unavailable instanceof IOException?unavailable.getMessage():"Setup could not finish. Check the provider, permission and installed model.");}});}catch(RejectedExecutionException busy){message("Wait for the current setup action to finish.");}}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())action.run();});}
    private void message(String text){ui(()->new AlertDialog.Builder(activity).setTitle("+plus AI").setMessage(text).setPositiveButton("OK",null).show());}
    @Override public void close(){worker.shutdown();}
}
