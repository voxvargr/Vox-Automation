package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Original native Java client. Profile tools, model loading and accepted runs remain on the PC. */
public final class AiChatActivity extends Activity implements AiChatManager.Listener {
    private static final int IMPORT = 7301, IMAGE = 7302, DOCUMENT = 7303, CAMERA = 7304;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService previews = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-previews"));
    private AiChatManager manager;
    private JSONObject latest = new JSONObject();
    private TextView status, peer, model, vision, threadStatus;
    private EditText input;
    private Spinner preset;
    private CheckBox web;
    private LinearLayout messages, attachments, options, settings, threadHeader, attachButtons;
    private ScrollView scroll;
    private Button send, stop, photo, addImage, addFile, newChat, history, mailHelp;
    private String session = "", sentDraft = "";
    private String lastAcceptedSeen = "";
    private String selectedModel = AiChatProtocol.DEFAULT_MODEL, selectedGeneralModel = AiChatProtocol.DEFAULT_MODEL, selectedVision = "qwen3.8-27b";
    private boolean rendering, initialized, sharedReviewed;
    private boolean conversationExpanded;
    private boolean restoreScroll;
    private int settingsScrollY, threadScrollY = -1, messageRenderGeneration;
    private String renderedConversation = "";
    private android.window.OnBackInvokedCallback threadBack;
    private int renderGeneration;
    private int selectedPresetIndex;
    private final Runnable saveDraft = this::persistDraft;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        try { manager = AiChatManager.get(this); }
        catch (Exception failure) {
            new AlertDialog.Builder(this).setMessage("Private chat storage is unavailable. Reopen Vox to recover.")
                    .setPositiveButton("Close", (dialog, which) -> finish()).show(); return;
        }
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout root = column(); root.setTag("chat_root");
        root.setPadding(dp(14), dp(8), dp(14), dp(8));
        // With edge-to-edge, adjustResize delivers IME insets; apply the union once.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(dp(14) + safe.left, dp(8) + safe.top, dp(14) + safe.right, dp(8) + safe.bottom);
            return WindowInsets.CONSUMED;
        });
        threadHeader = column(); threadHeader.setTag("chat_thread_header"); threadHeader.setVisibility(View.GONE);
        LinearLayout threadNavigation = row();
        Button back = button("â€¹ Back", v -> setConversationExpanded(false)); back.setTag("chat_thread_back");
        back.setContentDescription("Back to chat settings"); threadNavigation.addView(back);
        threadNavigation.addView(text("Conversation", 21), weight()); threadHeader.addView(threadNavigation);
        threadStatus = text("", 12); threadHeader.addView(threadStatus); root.addView(threadHeader);
        scroll = new ScrollView(this); scroll.setTag("chat_scroll"); scroll.setFillViewport(true);
        LinearLayout content = column(); scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        settings = column(); settings.setTag("chat_settings"); content.addView(settings);
        TextView title = text("Vox AI", 23); title.setPadding(0, 0, 0, dp(4)); settings.addView(title);
        peer = text("Private PC connection", 13); settings.addView(peer);
        status = text("Opening private chat historyâ€¦", 13); status.setPadding(0, dp(5), 0, dp(5)); settings.addView(status);
        options = column();
        settings.addView(button("Connection and model settings", v -> options.setVisibility(options.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        settings.addView(options);
        LinearLayout connection = row();
        connection.addView(button("Choose desktop", v -> {
            main.removeCallbacks(saveDraft);
            persistDraft();
            DesktopConnectionPanel.chooseDesktop(this, () -> { });
        }), weight());
        connection.addView(button("Refresh", v -> manager.refresh()), weight());
        connection.addView(button("Forget", v -> forget()), weight()); options.addView(connection);
        LinearLayout navigation = row();
        newChat = button("New chat", v -> { persistDraft(); manager.newSession(); });
        history = button("History", v -> chooseHistory());
        navigation.addView(newChat, weight()); navigation.addView(history, weight()); settings.addView(navigation);
        preset = new Spinner(this);
        preset.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"General", "D&D"}));
        preset.setContentDescription("Chat preset"); options.addView(preset);
        LinearLayout chatTools = row();
        chatTools.addView(button("Edit chat instructions", v -> editPrompt()), weight());
        chatTools.addView(button("Add chat widget", v -> {
            if (!AiChatWidgetProvider.requestPin(this)) status.setText("Long-press your home screen, open Widgets, then choose Vox Automation â†’ Vox AI Chat.");
        }), weight());
        options.addView(chatTools);
        mailHelp = button("Mail help", v -> showMailHelp());
        mailHelp.setContentDescription("Show Proton Mail chat commands and confirmation guidance");
        options.addView(mailHelp);
        model = text("Model: " + selectedModel, 14); model.setPadding(0, dp(7), 0, dp(7));
        model.setOnClickListener(v -> chooseModel(false)); model.setContentDescription("Choose main model"); options.addView(model);
        vision = text("Vision: " + selectedVision, 14); vision.setPadding(0, dp(7), 0, dp(7));
        vision.setOnClickListener(v -> chooseModel(true)); vision.setContentDescription("Choose vision model"); options.addView(vision);
        web = new CheckBox(this); web.setText("Allow this chat to search the web"); settings.addView(web);
        web.setOnCheckedChangeListener((button, checked) -> { if (!rendering) scheduleDraft(); });
        preset.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position != preset.getSelectedItemPosition()) return; // Ignore a stale queued restoration callback.
                int previous = selectedPresetIndex;
                selectedPresetIndex = position;
                if (!rendering && initialized) {
                    web.setChecked(AiChatProtocol.webAfterPresetSelection(previous, position, web.isChecked()));
                    if (previous == 0) selectedGeneralModel = selectedModel;
                    selectedModel = position == 1 ? AiChatProtocol.DEFAULT_MODEL : selectedGeneralModel;
                    model.setText("Model: " + AiChatProtocol.modelLabel(latest.optJSONArray("models"), selectedModel) + "  â–¾");
                    updateModelVisibility(position);
                    scheduleDraft();
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        messages = column(); messages.setTag("chat_messages"); content.addView(messages);
        messages.setOnClickListener(v -> { if (hasConversation()) setConversationExpanded(true); });
        attachments = column(); content.addView(attachments);
        LinearLayout composer = column(); composer.setTag("chat_composer"); root.addView(composer);
        attachButtons = row();
        photo = button("Take photo", v -> takePhoto());
        addImage = button("Photos", v -> picker(IMAGE, "image/*", true));
        addFile = button("Files", v -> picker(DOCUMENT, "*/*", true));
        attachButtons.addView(photo, weight()); attachButtons.addView(addImage, weight()); attachButtons.addView(addFile, weight()); composer.addView(attachButtons);
        input = new EditText(this); input.setTag("chat_input"); input.setHint("Ask your PC assistantâ€¦"); input.setMinLines(1); input.setMaxLines(5);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setSaveEnabled(false); // Drafts are restored only from the encrypted no-backup store.
        input.setGravity(Gravity.TOP); input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(AiChatProtocol.MAX_MESSAGE)}); composer.addView(input);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { if (!rendering) scheduleDraft(); }
            public void afterTextChanged(Editable value) { }
        });
        LinearLayout actions = row();
        send = button("Send", v -> { main.removeCallbacks(saveDraft); persistDraft(); sentDraft = input.getText().toString(); manager.send(); });
        send.setTag("chat_send");
        stop = button("Stop PC run", v -> manager.stop());
        actions.addView(send, weight()); actions.addView(stop, weight()); composer.addView(actions);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            WindowInsets insets = root.getRootWindowInsets();
            boolean typing = insets != null && insets.isVisible(WindowInsets.Type.ime());
            int available = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
            boolean compact = typing && available < dp(340);
            int lines = compact ? 1 : typing ? 3 : 5;
            if (input.getMaxLines() != lines) input.setMaxLines(lines);
            int chrome = compact ? View.GONE : View.VISIBLE;
            if (attachButtons.getVisibility() != chrome) attachButtons.setVisibility(chrome);
            if (threadStatus.getVisibility() != chrome) threadStatus.setVisibility(chrome);
            // A landscape keyboard can leave less than three controls' height.
            // System Back still closes the IME first and restores the thread toolbar.
            int header = conversationExpanded && !(typing && available < dp(220)) ? View.VISIBLE : View.GONE;
            if (threadHeader.getVisibility() != header) threadHeader.setVisibility(header);
        });
        root.setFocusableInTouchMode(true); root.requestFocus();
        setContentView(root);
        root.requestApplyInsets();
        if (saved != null) {
            sharedReviewed = saved.getBoolean("shared_reviewed");
            setConversationExpanded(saved.getBoolean("conversation_expanded"));
            settingsScrollY = saved.getInt("settings_scroll"); threadScrollY = saved.getInt("thread_scroll", -1);
            restoreScroll = true;
        }
    }

    @Override protected void onStart() {
        super.onStart(); if (manager != null) manager.foreground(this);
    }
    @Override protected void onStop() {
        main.removeCallbacks(saveDraft); persistDraft();
        if (manager != null) manager.background(this);
        super.onStop();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("shared_reviewed", sharedReviewed);
        if (scroll != null) {
            state.putBoolean("conversation_expanded", conversationExpanded);
            state.putInt("settings_scroll", conversationExpanded ? settingsScrollY : scroll.getScrollY());
            state.putInt("thread_scroll", conversationExpanded ? scroll.getScrollY() : threadScrollY);
        }
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && threadBack != null) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(threadBack);
        previews.shutdownNow(); super.onDestroy();
    }
    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        // API 31/32 gestures dispatch Back keys. Newer Android uses the registered dispatcher.
        if (Build.VERSION.SDK_INT < 33 && keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled() && conversationExpanded) {
            setConversationExpanded(false); return true;
        }
        return super.onKeyUp(keyCode, event);
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent); sharedReviewed = false; reviewShared();
    }

    private void scheduleDraft() { main.removeCallbacks(saveDraft); main.postDelayed(saveDraft, 350); }
    private void persistDraft() {
        if (manager == null || input == null || !initialized || rendering) return;
        manager.draft(input.getText().toString(), presetKey(), selectedModel, selectedVision, web.isChecked(), session, latest.optString("peer"));
    }
    private String presetKey() { return new String[]{"general", "dnd"}[preset.getSelectedItemPosition()]; }

    private boolean hasConversation() {
        JSONArray entries = latest.optJSONArray("messages");
        return (entries != null && entries.length() > 0) || latest.optJSONObject("run") != null;
    }

    /** Presentation only: keep the same composer, manager listener and screen connection lease. */
    private void setConversationExpanded(boolean expanded) {
        if (conversationExpanded == expanded) return;
        if (expanded) settingsScrollY = scroll.getScrollY(); else threadScrollY = scroll.getScrollY();
        conversationExpanded = expanded;
        settings.setVisibility(expanded ? View.GONE : View.VISIBLE);
        threadHeader.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (Build.VERSION.SDK_INT >= 33) {
            if (expanded) {
                threadBack = () -> setConversationExpanded(false);
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, threadBack);
            } else if (threadBack != null) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(threadBack); threadBack = null;
            }
        }
        renderMessages(latest, false);
        int generation = ++messageRenderGeneration;
        scroll.post(() -> {
            if (generation != messageRenderGeneration) return;
            if (expanded && threadScrollY < 0) scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
            else scroll.scrollTo(0, expanded ? threadScrollY : settingsScrollY);
        });
    }

    @Override public void changed(JSONObject state, String message) {
        if (isFinishing() || isDestroyed() || input == null) return;
        JSONObject previous = latest; latest = state; rendering = true;
        boolean firstRender = !initialized;
        String nextSession = state.optString("session_id");
        boolean switched = !session.equals(nextSession);
        String acceptedId = state.optString("last_accepted");
        boolean accepted = !acceptedId.isEmpty() && !acceptedId.equals(lastAcceptedSeen) && state.optString("draft").isEmpty()
                && (input.getText().toString().equals(previous.optString("draft")) || input.getText().toString().equals(sentDraft));
        if (!initialized || switched || accepted) {
            input.setText(state.optString("draft"));
            input.setSelection(input.length());
        }
        if (!initialized || switched) {
            String key = state.optString("preset", "general");
            selectedPresetIndex = "dnd".equals(key) ? 1 : 0;
            preset.setSelection(selectedPresetIndex);
            updateModelVisibility(selectedPresetIndex); // Update visibility based on restored preset
            web.setChecked(state.optBoolean("web"));
            selectedGeneralModel = AiChatProtocol.preferredModel(state.optString("general_model", state.optString("model", AiChatProtocol.DEFAULT_MODEL)));
            selectedModel = selectedPresetIndex == 1 ? AiChatProtocol.DEFAULT_MODEL : selectedGeneralModel;
            selectedVision = state.optString("vision_model", "qwen3.8-27b");
        }
        session = nextSession;
        if (!initialized && !state.optString("peer").isEmpty()) options.setVisibility(View.GONE);
        initialized = true;
        String detail = message;
        if ("dnd".equals(state.optString("preset"))) {
            JSONObject currentRun = state.optJSONObject("run");
            JSONObject knowledge = currentRun == null ? null : currentRun.optJSONObject("knowledge");
            String primary = knowledge == null ? state.optString("primary_edition") : knowledge.optString("primary_edition");
            detail = AiChatProtocol.editionLabel(primary) + " Â· " + message;
            if (knowledge != null && knowledge.optInt("review_count") > 0)
                detail += " Â· " + knowledge.optInt("review_count") + " source reviews pending";
            if (knowledge != null && knowledge.has("conclusion_saved") && !knowledge.optBoolean("conclusion_saved"))
                detail += " Â· Shared research save pending";
        }
        status.setText(detail);
        threadStatus.setText(detail);
        String peerId = state.optString("peer"); peer.setText(peerId.isEmpty() ? "Choose a Tailscale desktop on Vox's main screen" : "PC: " + peerId);
        model.setText("Model: " + AiChatProtocol.modelLabel(state.optJSONArray("models"), selectedModel) + "  â–¾");
        vision.setText("Vision: " + AiChatProtocol.modelLabel(state.optJSONArray("models"), selectedVision) + "  â–¾");
        JSONObject run = state.optJSONObject("run"); boolean active = run != null && !AiChatProtocol.terminal(run.optString("status"));
        boolean busy = state.optBoolean("busy");
        input.setEnabled(!busy && !(state.optJSONObject("submission") != null && !state.optBoolean("submission_accepted")));
        send.setEnabled(!busy && !active); stop.setEnabled(active && !busy);
        photo.setEnabled(!busy); addImage.setEnabled(!busy); addFile.setEnabled(!busy); newChat.setEnabled(!busy); history.setEnabled(!busy);
        if (switched && !firstRender) threadScrollY = -1;
        renderMessages(state, switched && !firstRender); renderAttachments(state.optJSONArray("attachments"), busy);
        if (restoreScroll) {
            restoreScroll = false;
            int generation = ++messageRenderGeneration;
            scroll.post(() -> {
                if (generation == messageRenderGeneration) scroll.scrollTo(0, conversationExpanded ? Math.max(0, threadScrollY) : settingsScrollY);
            });
        }
        rendering = false;
        lastAcceptedSeen = acceptedId;
        reviewShared();
    }

    private void renderMessages(JSONObject state, boolean switched) {
        JSONArray entries = state.optJSONArray("messages");
        JSONObject run = state.optJSONObject("run");
        String signature = conversationExpanded + ":" + state.optString("session_id") + ":" + entries + ":" + run;
        if (signature.equals(renderedConversation)) return;
        renderedConversation = signature;
        int oldY = scroll.getScrollY();
        boolean follow = switched || scroll.getChildAt(0).getHeight() - scroll.getHeight() - oldY <= dp(48);
        messages.removeAllViews();
        if (!conversationExpanded && hasConversation()) {
            TextView hint = text("Tap the conversation to open full screen", 13);
            hint.setPadding(0, dp(10), 0, dp(4)); messages.addView(hint);
            hint.setOnClickListener(v -> setConversationExpanded(true));
        }
        if (entries != null) for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i); if (row == null) continue;
            TextView label = text("user".equals(row.optString("role")) ? "You" : "Assistant", 12);
            label.setPadding(0, dp(12), 0, dp(3)); messages.addView(label);
            conversationText(row.optString("content"));
        }
        if (run != null) {
            TextView label = text("PC run: " + run.optString("status") + " Â· " + run.optString("phase"), 12);
            label.setPadding(0, dp(15), 0, dp(3)); messages.addView(label);
            boolean inHistory = false;
            if (AiChatProtocol.terminal(run.optString("status")) && entries != null) for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry != null && (run.optString("id").equals(entry.optString("run_id"))
                        || (i == entries.length() - 1 && "assistant".equals(entry.optString("role")) && run.optString("text").equals(entry.optString("content"))))) inHistory = true;
            }
            if (!inHistory) conversationText(run.optString("text"));
            String diagnostic = LmStudioDiagnostics.display(run.optJSONObject("diagnostic"), true);
            if (!diagnostic.isEmpty()) conversationText(diagnostic);
            else if (!run.optString("error").isEmpty()) messages.addView(text(pcErrorMessage(run.optString("error")), 13));
        }
        if ((entries == null || entries.length() == 0) && run == null)
            messages.addView(text("Pick a preset and model, add an optional photo or file, and send your question. Accepted jobs continue on the PC when you leave this screen.", 15));
        if (!conversationExpanded && hasConversation()) for (int i = 0; i < messages.getChildCount(); i++)
            messages.getChildAt(i).setOnClickListener(v -> setConversationExpanded(true));
        int generation = ++messageRenderGeneration;
        scroll.post(() -> {
            if (generation != messageRenderGeneration) return;
            if (conversationExpanded && follow) scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
            else scroll.scrollTo(0, oldY);
        });
    }
    private void conversationText(String value) {
        TextView content = text(value, 15);
        content.setTextIsSelectable(conversationExpanded);
        messages.addView(content);
    }
    private static String pcErrorMessage(String code) {
        switch (code) {
            case "lmstudio_unavailable":
                return "LM Studio's local server is unavailable. Open LM Studio on the PC and start its server, then send the question again.";
            case "lmstudio_request_failed":
            case "model_stream_failed":
                return "LM Studio rejected this model request. Check its model error on the PC, then select another downloaded model and send again.";
            case "model_connection_lost":
            case "model_stream_interrupted":
            case "cancellation_unconfirmed":
                return "The PC could not confirm that LM Studio finished. Check LM Studio on the PC; its inference reservation needs recovery before another model can run.";
            case "weather_location_required":
                return "Include a US city and state so I can check the right forecast, for example Springfield, IL.";
            case "weather_location_ambiguous":
            case "weather_ambiguous":
                return "More than one place matched that location. Specify the city and state, or try a nearby distinct city.";
            case "weather_location_not_found":
            case "weather_not_found":
                return "I couldn't find that US city and state. Check the spelling or try a nearby city.";
            case "weather_location_mismatch":
            case "weather_mismatch":
                return "The weather service returned a different location, so I couldn't verify this forecast. Include the city and state again.";
            case "weather_date_not_supported":
                return "Use today, tonight, tomorrow, or one date such as December 12th 2026. Invalid or conflicting dates and other date formats are not supported.";
            case "weather_forecast_stale":
                return "The available forecast is out of date, so I couldn't verify current weather. Try again later.";
            case "weather_forecast_period_unavailable":
            case "weather_period_unavailable":
                return "The weather service has no forecast for the requested date or period. Try a date within the available forecast range, or check again later.";
            case "weather_forecast_invalid":
                return "The weather service returned incomplete or invalid data, so I couldn't verify that forecast. Try again later.";
            case "weather_provider_unavailable":
                return "The weather service is unavailable right now. Try again later.";
            case "web_research_no_readable_sources":
                return "I found links but couldn't read enough source content to verify an answer. Try a different question or add a publicly readable source link.";
            case "knowledge_unavailable":
                return "The D&D knowledge service is unavailable. Start it on the PC, then send a new question.";
            case "knowledge_authorization_required":
                return "The PC helper needs its private D&D knowledge-service credential configured.";
            case "knowledge_invalid_response":
            case "knowledge_response_too_large":
                return "The D&D service returned an unusable response. Check its status on the PC.";
            case "knowledge_command_usage":
                return "Use /classify SOURCE_ID 3.5e (or 5e 2014, revised 5e, other, neutral). "
                        + "For printed pages use /page SOURCE_ID PDF_POSITION PRINTED_PAGE. "
                        + "For proposed tags use /tag PROPOSAL_ID confirm or /tag PROPOSAL_ID YOUR_VALUE.";
            case "web_search_unavailable":
                return "Web search is unavailable right now. Try again later or add a source link I can read.";
            case "context_too_large":
            case "vision_context_too_large":
                return "This conversation or its attachments exceed the model's context limit. Start a new chat or shorten the message and attachments.";
            default:
                return "PC reported: " + code;
        }
    }
    private void renderAttachments(JSONArray files, boolean busy) {
        attachments.removeAllViews(); int epoch = ++renderGeneration;
        if (files == null) return;
        for (int i = 0; i < files.length(); i++) {
            JSONObject file = files.optJSONObject(i); if (file == null) continue;
            int index = i;
            LinearLayout row = row();
            if (file.optBoolean("image")) {
                ImageView preview = new ImageView(this); preview.setContentDescription("Preview " + file.optString("name"));
                preview.setScaleType(ImageView.ScaleType.CENTER_CROP); row.addView(preview, new LinearLayout.LayoutParams(dp(52), dp(52)));
                previews.execute(() -> {
                    try (InputStream input = manager.store.openBlob(file.getString("id"))) {
                        BitmapFactory.Options options = new BitmapFactory.Options(); options.inSampleSize = 8;
                        Bitmap bitmap = BitmapFactory.decodeStream(input, null, options);
                        main.post(() -> { if (!isDestroyed() && epoch == renderGeneration) preview.setImageBitmap(bitmap); else if (bitmap != null) bitmap.recycle(); });
                    } catch (Exception ignored) { }
                });
                preview.setOnClickListener(v -> previewImage(file));
            }
            TextView name = text(file.optString("name") + " Â· " + ((file.optLong("size") + 1023) / 1024) + " KiB", 13);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = button("Remove", v -> manager.removeAttachment(index)); remove.setEnabled(!busy); row.addView(remove);
            attachments.addView(row);
        }
    }
    private void previewImage(JSONObject file) {
        previews.execute(() -> {
            try (InputStream input = manager.store.openBlob(file.getString("id"))) {
                BitmapFactory.Options options = new BitmapFactory.Options(); options.inSampleSize = 2;
                Bitmap bitmap = BitmapFactory.decodeStream(input, null, options);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) { if (bitmap != null) bitmap.recycle(); return; }
                    ImageView image = new ImageView(this); image.setAdjustViewBounds(true); image.setImageBitmap(bitmap);
                    new AlertDialog.Builder(this).setTitle(file.optString("name")).setView(image).setPositiveButton("Close", null)
                            .setOnDismissListener(dialog -> { image.setImageDrawable(null); if (bitmap != null) bitmap.recycle(); }).show();
                });
            } catch (Exception failure) { main.post(() -> status.setText("Private image preview unavailable.")); }
        });
    }

    private void picker(int request, String mime, boolean multiple) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        try { startActivityForResult(intent, request); } catch (Exception failure) { status.setText("No document picker is available."); }
    }
    private void takePhoto() {
        if (latest.optJSONArray("attachments") != null && latest.optJSONArray("attachments").length() >= AiChatProtocol.MAX_ATTACHMENTS) {
            status.setText("Remove an attachment before taking another photo."); return;
        }
        previews.execute(() -> {
            try {
                String old = manager.store.camera();
                if (!old.isEmpty()) manager.store.cameraFile(old).delete();
                String id = AiChatProtocol.id(); manager.store.saveCamera(id);
                Uri uri = Uri.parse("content://" + getPackageName() + ".aichat/capture/" + id);
                main.post(() -> {
                    Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    intent.setClipData(ClipData.newRawUri("Vox photo", uri));
                    try { startActivityForResult(intent, CAMERA); }
                    catch (Exception failure) { manager.recoverCamera(true); status.setText("No camera app is available."); }
                });
            } catch (Exception failure) { main.post(() -> status.setText("Private camera storage unavailable.")); }
        });
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (manager == null) return;
        if (request == CAMERA) {
            try {
                String id = manager.store.camera();
                if (!id.isEmpty()) revokeUriPermission(Uri.parse("content://" + getPackageName() + ".aichat/capture/" + id), Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) { }
            manager.recoverCamera(result != RESULT_OK); return;
        }
        if (result != RESULT_OK || data == null) return;
        List<Uri> uris = selectedUris(data);
        if (request == IMPORT && !uris.isEmpty()) manager.importConnection(uris.get(0));
        else if (request == IMAGE || request == DOCUMENT) manager.attach(uris, request == IMAGE);
    }
    private List<Uri> selectedUris(Intent data) {
        List<Uri> result = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount() && i <= AiChatProtocol.MAX_ATTACHMENTS; i++) {
            Uri uri = clip.getItemAt(i).getUri(); if (uri != null && "content".equals(uri.getScheme())) result.add(uri);
        }
        else if (data.getData() != null && "content".equals(data.getData().getScheme())) result.add(data.getData());
        return result;
    }

    private void reviewShared() {
        try { reviewSharedInternal(); }
        catch (RuntimeException malformed) { sharedReviewed = true; status.setText("The shared content could not be read. Choose its file from Photos or Files instead."); }
    }
    private void reviewSharedInternal() {
        if (!initialized || sharedReviewed || isFinishing() || isDestroyed()) return;
        Intent intent = getIntent();
        if (!Intent.ACTION_SEND.equals(intent.getAction()) && !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) return;
        sharedReviewed = true;
        CharSequence extra = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String shared = extra == null ? "" : extra.toString();
        if (shared.length() > AiChatProtocol.MAX_MESSAGE) shared = shared.substring(0, AiChatProtocol.MAX_MESSAGE);
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> values = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (values != null) uris.addAll(values);
        } else {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM); if (uri != null) uris.add(uri);
        }
        if (uris.isEmpty()) uris.addAll(selectedUris(intent));
        uris.removeIf(uri -> uri == null || !"content".equals(uri.getScheme()));
        String text = shared;
        new AlertDialog.Builder(this).setTitle("Review shared content")
                .setMessage((text.isEmpty() ? "" : text.substring(0, Math.min(500, text.length())) + "\n\n") + uris.size()
                        + " attachment(s). Add to this conversation for review; nothing is sent until you tap Send.")
                .setPositiveButton("Add to draft", (dialog, which) -> {
                    if (!text.isEmpty()) { input.setText((input.getText().length() == 0 ? "" : input.getText() + "\n") + text); persistDraft(); }
                    if (!uris.isEmpty()) manager.attach(uris, intent.getType() != null && intent.getType().startsWith("image/"));
                }).setNegativeButton("Cancel", null).show();
    }

    private void chooseHistory() {
        JSONArray sessions = latest.optJSONArray("sessions");
        List<String> ids = new ArrayList<>(), titles = new ArrayList<>();
        if (sessions != null) for (int i = 0; i < sessions.length(); i++) {
            JSONObject item = sessions.optJSONObject(i);
            if (item != null && AiChatProtocol.uuid(item.optString("id"))) { ids.add(item.optString("id")); titles.add(item.optString("title", "Conversation")); }
        }
        JSONObject drafts = latest.optJSONObject("drafts");
        if (drafts != null) {
            java.util.Iterator<String> keys = drafts.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                if (AiChatProtocol.uuid(id) && !ids.contains(id)) {
                    JSONObject value = drafts.optJSONObject(id); String draft = value == null ? "" : value.optString("draft");
                    ids.add(id); titles.add(draft.isBlank() ? "Local conversation Â· " + id.substring(0, 8) : "Local draft Â· " + draft.substring(0, Math.min(60, draft.length())));
                }
            }
        }
        if (ids.isEmpty()) { status.setText("No saved conversations yet. Start a new chat or refresh after connecting."); return; }
        new AlertDialog.Builder(this).setTitle("Conversations").setItems(titles.toArray(new String[0]), (dialog, index) -> { persistDraft(); manager.chooseSession(ids.get(index)); }).setNegativeButton("Close", null).show();
    }
    private void updateModelVisibility(int presetIndex) {
        // Show model options only for General chat (preset 0)
        boolean showModels = presetIndex == 0;
        if (mailHelp != null) mailHelp.setVisibility(showModels ? View.VISIBLE : View.GONE);
        if (model != null) {
            model.setVisibility(showModels ? View.VISIBLE : View.GONE);
        }
        if (vision != null) {
            vision.setVisibility(showModels ? View.VISIBLE : View.GONE);
        }
    }

    private void showMailHelp() {
        new AlertDialog.Builder(this).setTitle("Proton Mail in General chat")
                .setMessage("Try /mail search adventure science, /mail inbox, /mail filters or /mail help. "
                        + "You can also use /mail please find the email about membership with adventure science center. "
                        + "Filter changes first show a preview. Send /mail confirm TOKEN in that same chat within 15 minutes, "
                        + "or /mail cancel TOKEN. With the configured extension permission, your phone confirmation authorizes "
                        + "only that exact action without a second PC prompt. A pending response is not proof a change was saved. "
                        + "Read and search commands do not change mail. Mail commands stay local to the selected PC and do not use web search. "
                        + "This help does not send a command or change your draft.")
                .setPositiveButton("Close", null).show();
    }

    private void editPrompt() {
        final String key = presetKey();
        final String label = new String[]{"General", "D&D"}[preset.getSelectedItemPosition()];
        JSONObject custom = latest.optJSONObject("custom_prompts");
        JSONObject defaults = latest.optJSONObject("preset_defaults");
        boolean hasCustom = custom != null && custom.has(key);
        final String desktop = defaults == null ? "" : defaults.optString(key);
        LinearLayout panel = column(); panel.setPadding(dp(20), dp(4), dp(20), 0);
        CheckBox useDesktop = new CheckBox(this); useDesktop.setText("Use instructions from PC");
        useDesktop.setChecked(!hasCustom); panel.addView(useDesktop);
        TextView help = text("Applies to this chat type on this phone, starting with the next Send. "
                + "Describe its role, tone and answer style. Web access still uses the chat's checkbox.", 14);
        panel.addView(help);
        EditText editor = new EditText(this); editor.setSaveEnabled(false);
        editor.setGravity(Gravity.TOP); editor.setMinLines(5); editor.setMaxLines(9);
        editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setFilters(new InputFilter[]{(source, start, end, dest, dstart, dend) -> {
            int remaining = AiChatProtocol.MAX_SYSTEM_PROMPT
                    - Character.codePointCount(dest, 0, dstart) - Character.codePointCount(dest, dend, dest.length());
            if (remaining <= 0) return "";
            if (Character.codePointCount(source, start, end) <= remaining) return null;
            return source.subSequence(start, Character.offsetByCodePoints(source, start, remaining));
        }});
        editor.setHint(defaults == null || !defaults.has(key)
                ? "PC instructions are not cached yet. Refresh the connection to view them."
                : "Optional instructions, up to 2,000 characters");
        editor.setContentDescription(label + " system prompt");
        editor.setText(hasCustom ? custom.optString(key) : desktop); editor.setEnabled(hasCustom); panel.addView(editor);
        String[] unsaved = {editor.getText().toString()};
        useDesktop.setOnCheckedChangeListener((view, checked) -> {
            if (checked) { unsaved[0] = editor.getText().toString(); editor.setText(desktop); }
            else editor.setText(unsaved[0]);
            editor.setEnabled(!checked);
        });
        ScrollView scroll = new ScrollView(this); scroll.addView(panel);
        new AlertDialog.Builder(this).setTitle(label + " instructions").setView(scroll)
                .setPositiveButton("Save", (dialog, which) -> manager.prompt(key, useDesktop.isChecked() ? null : editor.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseModel(boolean forVision) {
        if (preset.getSelectedItemPosition() == 1) return;
        JSONArray catalog = AiChatProtocol.publicModels(latest.optJSONArray("models")); List<String> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (catalog != null) for (int i = 0; i < catalog.length(); i++) {
            JSONObject value = catalog.optJSONObject(i);
            if (value != null && !value.optString("id").isEmpty() && (!forVision || value.optBoolean("vision"))) {
                ids.add(value.optString("id")); labels.add(AiChatProtocol.modelLabel(value));
            }
        }
        if (ids.isEmpty()) { status.setText("No compatible models are available from this PC. Refresh the connection."); return; }
        new AlertDialog.Builder(this).setTitle(forVision ? "Vision model" : "Main model")
                .setItems(labels.toArray(new String[0]), (dialog, index) -> selectModel(forVision, ids.get(index)))
                .setNegativeButton("Close", null).show();
    }
    private void selectModel(boolean forVision, String id) {
        if (preset.getSelectedItemPosition() == 1) return;
        if (id.isEmpty() || id.length() > 256 || id.contains("\n") || id.contains("\r")) { status.setText("Invalid model ID."); return; }
        if (forVision) { selectedVision = id; vision.setText("Vision: " + AiChatProtocol.modelLabel(latest.optJSONArray("models"), id) + "  â–¾"); }
        else { id = AiChatProtocol.preferredModel(id); selectedModel = id; selectedGeneralModel = id; model.setText("Model: " + AiChatProtocol.modelLabel(latest.optJSONArray("models"), id) + "  â–¾"); }
        persistDraft();
    }
    private void forget() {
        new AlertDialog.Builder(this).setTitle("Forget local chat data?")
                .setMessage("Remove this phone's encrypted drafts, cached chats and attachments for all desktops, plus its old imported chat credential. Your shared desktop selection stays selected. PC conversations and accepted PC jobs remain on the PC.")
                .setPositiveButton("Forget local data", (dialog, which) -> manager.forget()).setNegativeButton("Cancel", null).show();
    }

    private TextView text(String value, int size) { TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setAutoLinkMask(0); view.setSaveEnabled(false); return view; }
    private Button button(String label, View.OnClickListener listener) { Button button = new Button(this); button.setText(label); button.setTextSize(12); button.setOnClickListener(listener); return button; }
    private LinearLayout column() { LinearLayout result = new LinearLayout(this); result.setOrientation(LinearLayout.VERTICAL); return result; }
    private LinearLayout row() { LinearLayout result = new LinearLayout(this); result.setOrientation(LinearLayout.HORIZONTAL); result.setGravity(Gravity.CENTER_VERTICAL); return result; }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
