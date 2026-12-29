package dev.voxvargr.automation;

import android.app.Activity;
import android.os.Bundle;
import android.text.*;
import android.widget.*;
import android.view.WindowManager;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Disposable emulator-only text field: the stock Budgie overlay inserts its result into another app. */
public final class StockDictationTarget extends Activity {
    @Override public void onCreate(Bundle state){super.onCreate(state);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(48,120,48,48);
        TextView title=new TextView(this);title.setText("Stock Budgie local cleanup test target");root.addView(title);
        EditText input=new EditText(this);input.setHint("Speak into Budgie");input.setMinLines(8);input.setGravity(android.view.Gravity.TOP);root.addView(input);
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){try(FileOutputStream output=new FileOutputStream(new File(getCacheDir(),"stock-budgie-inserted.txt"))){output.write(text.toString().getBytes(StandardCharsets.UTF_8));}catch(IOException ignored){}}
        });
        setContentView(root);input.requestFocus();getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
}
