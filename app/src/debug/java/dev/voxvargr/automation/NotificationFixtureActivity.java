package dev.voxvargr.automation;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Debug-only visible UID for scheduling hardware-free user-initiated test jobs. */
public final class NotificationFixtureActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("Isolated notification lifecycle verification");
        setContentView(text);
    }
}
