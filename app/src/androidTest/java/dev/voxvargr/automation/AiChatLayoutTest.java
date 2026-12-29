package dev.voxvargr.automation;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.text.Layout;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ListView;
import android.view.inspector.WindowInspector;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Real Activity/IME layout with private synthetic history and a transport that cannot reach a PC. */
@RunWith(AndroidJUnit4.class)
public final class AiChatLayoutTest {
    private static final String QUESTION = "Synthetic user question";
    private static final String ANSWER = "Synthetic saved reply [S1].";
    private static final String DRAFT = "PRIVATE_LAYOUT_DRAFT: this stays in encrypted chat storage";
    private static final String SOURCE_TITLE = "Synthetic source should not be displayed";
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final OfflineTransport transport = new OfflineTransport();
    private AiChatStore store;
    private AiChatManager manager, previousManager;
    private Field singleton;
    private ActivityScenario<AiChatActivity> scenario;

    @Before public void setup() throws Exception {
        Context context = instrumentation.getTargetContext();
        store = new AiChatStore(context, "-chatlayout");
        store.clearForTest();
        store.saveState(syntheticState());
        manager = new AiChatManager(context, store, transport);
        singleton = AiChatManager.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousManager = (AiChatManager) singleton.get(null);
        singleton.set(null, manager);
        scenario = ActivityScenario.launch(new Intent(context, AiChatActivity.class));
        await(activity -> DRAFT.equals(input(activity).getText().toString()), "Synthetic draft did not load");
    }

    @After public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        if (manager != null) manager.closeForTest();
        if (singleton != null) singleton.set(null, previousManager);
        if (store != null) store.clearForTest();
    }

    @Test public void modelPickerShowsDownloadSizesButSelectsRawIdsAndKeepsCompletedWarnings() throws Exception {
        JSONObject state = syntheticState().put("models", new JSONArray()
                .put(new JSONObject().put("id", "fixture-model").put("size_bytes", 8L * 1024 * 1024 * 1024))
                .put(new JSONObject().put("id", "other-model").put("size_bytes", 2L * 1024 * 1024 * 1024)));
        JSONObject diagnostic = new JSONObject().put("schema", 1).put("source", "lmstudio")
                .put("code", "memory_fit_warning").put("message", "Review the model's PC memory settings.")
                .put("model", "fixture-model").put("severity", "warning").put("runtime_state", "completed");
        state.getJSONObject("run").put("diagnostic", diagnostic);
        scenario.onActivity(activity -> {
            activity.changed(state, "completed");
            assertNotNull(findText(activity.getWindow().getDecorView(), "Model: fixture-model · 8.0 GiB download  ▾"));
            assertNotNull(findText(tagged(activity, "chat_messages"), LmStudioDiagnostics.display(diagnostic, true)));
            try {
                java.lang.reflect.Method picker = AiChatActivity.class.getDeclaredMethod("chooseModel", boolean.class);
                picker.setAccessible(true); picker.invoke(activity, false);
            } catch (Exception failure) { throw new AssertionError(failure); }
        });
        instrumentation.waitForIdleSync();
        scenario.onActivity(activity -> {
            ListView choices = null;
            for (View root : WindowInspector.getGlobalWindowViews()) {
                ListView candidate = findList(root);
                if (candidate != null && candidate.getAdapter() != null && candidate.getAdapter().getCount() == 3)
                    choices = candidate;
            }
            assertNotNull("Model picker list should be visible", choices);
            assertEquals("other-model · 2.0 GiB download", choices.getAdapter().getItem(1));
            choices.performItemClick(choices.getChildAt(1), 1, choices.getAdapter().getItemId(1));
            try {
                Field selected = AiChatActivity.class.getDeclaredField("selectedModel"); selected.setAccessible(true);
                assertEquals("other-model", selected.get(activity));
            } catch (Exception failure) { throw new AssertionError(failure); }
            assertNotNull(findText(activity.getWindow().getDecorView(), "Model: other-model · 2.0 GiB download  ▾"));
        });
        assertEquals("Metadata and UI must not start model requests", 0, transport.requests.get());
    }

    private static ListView findList(View root) {
        if (root instanceof ListView) return (ListView) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            ListView found = findList(((ViewGroup) root).getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    @Test public void tappingMessageOpensThreadAndBothBackActionsPreserveDraftAndLease() throws Exception {
        scenario.onActivity(activity -> {
            View messages = tagged(activity, "chat_messages");
            assertNotNull(findText(messages, QUESTION));
            assertNotNull(findText(messages, ANSWER));
            assertNull("Structured source titles should be hidden", findText(messages, "[S1] " + SOURCE_TITLE));
            assertEquals(View.GONE, tagged(activity, "chat_thread_header").getVisibility());
            assertEquals(View.VISIBLE, tagged(activity, "chat_settings").getVisibility());
        });
        tapQuestion();
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.VISIBLE,
                "Tapping message text did not open the conversation");
        scenario.onActivity(activity -> {
            assertEquals(View.GONE, tagged(activity, "chat_settings").getVisibility());
            assertEquals(DRAFT, input(activity).getText().toString());
            assertNotNull(findText(tagged(activity, "chat_messages"), QUESTION));
            assertNotNull(findText(tagged(activity, "chat_messages"), ANSWER));
            assertNull(findText(tagged(activity, "chat_messages"), "[S1] " + SOURCE_TITLE));
            tagged(activity, "chat_thread_back").performClick();
        });
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.GONE,
                "Toolbar Back did not restore settings");
        scenario.onActivity(activity -> {
            assertEquals(View.VISIBLE, tagged(activity, "chat_settings").getVisibility());
            assertEquals(DRAFT, input(activity).getText().toString());
        });
        tapQuestion();
        pressSystemBack();
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.GONE,
                "System Back did not restore settings");
        assertEquals("Changing presentation must not reacquire a chat lease", 1, transport.acquires.get());
        assertEquals("Changing presentation must not detach the screen", 0, transport.releases.get());
        assertEquals("Viewing history must not contact a PC or send Stop", 0, transport.requests.get());
        assertEquals("Source records must remain in saved history", SOURCE_TITLE,
                store.state().getJSONArray("messages").getJSONObject(1).getJSONArray("sources").getJSONObject(0).getString("title"));
    }

    @Test public void recreationRestoresThreadModeWithoutPuttingPrivateChatInSavedInstanceState() {
        tapQuestion();
        scenario.onActivity(activity -> {
            Bundle saved = new Bundle();
            activity.onSaveInstanceState(saved);
            Parcel parcel = Parcel.obtain();
            try {
                parcel.writeBundle(saved);
                byte[] bytes = parcel.marshall();
                for (String secret : new String[]{DRAFT, QUESTION, ANSWER, SOURCE_TITLE}) {
                    assertFalse("Private chat text reached the saved instance Bundle", contains(bytes, secret.getBytes(StandardCharsets.UTF_8)));
                    assertFalse("Private chat text reached the saved instance Bundle", contains(bytes, secret.getBytes(StandardCharsets.UTF_16LE)));
                }
            } finally { parcel.recycle(); }
        });
        scenario.recreate();
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.VISIBLE
                        && DRAFT.equals(input(activity).getText().toString()),
                "Recreation did not restore the expanded conversation and encrypted draft");
        scenario.onActivity(activity -> {
            assertEquals(View.GONE, tagged(activity, "chat_settings").getVisibility());
            assertNotNull(findText(tagged(activity, "chat_messages"), ANSWER));
            tagged(activity, "chat_thread_back").performClick();
            assertEquals(View.VISIBLE, tagged(activity, "chat_settings").getVisibility());
        });
        assertEquals(0, transport.requests.get());
    }

    @Test public void multilineCursorAndSendStayAboveImeWithSettingsOpenAndInThread() throws Exception {
        // The temporary secure setting affects only a disposable emulator and is restored below.
        assumeTrue("Keyboard geometry fixture requires an isolated emulator",
                "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        String oldKeyboardSetting = shell("settings get secure show_ime_with_hard_keyboard").trim();
        assertTrue("Unexpected hardware-keyboard setting", "null".equals(oldKeyboardSetting)
                || "0".equals(oldKeyboardSetting) || "1".equals(oldKeyboardSetting));
        try {
            enableSoftwareKeyboard();
            showMultilineKeyboard();
            await(AiChatLayoutTest::imeVisible, "Software keyboard did not open");
            instrumentation.waitForIdleSync();
            settleInput();
            scenario.onActivity(activity -> {
                assertEquals(View.VISIBLE, tagged(activity, "chat_settings").getVisibility());
                assertComposerAboveKeyboard(activity);
                activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input(activity).getWindowToken(), 0);
            });
            await(activity -> !imeVisible(activity), "Software keyboard did not close");
            tapQuestion();
            showMultilineKeyboard();
            await(AiChatLayoutTest::imeVisible, "Thread keyboard did not open");
            instrumentation.waitForIdleSync();
            settleInput();
            scenario.onActivity(activity -> {
                assertEquals(View.GONE, tagged(activity, "chat_settings").getVisibility());
                assertComposerAboveKeyboard(activity);
            });
            saveScreenshot("portrait-ime");
            assertFirstBackClosesKeyboardThenReturnsToSettings();
        } catch (AssertionError failure) {
            recordFailureScreenshot("portrait-failure", failure);
            throw failure;
        } finally {
            scenario.onActivity(activity -> activity.getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(input(activity).getWindowToken(), 0));
            if ("null".equals(oldKeyboardSetting)) shell("settings delete secure show_ime_with_hard_keyboard");
            else shell("settings put secure show_ime_with_hard_keyboard " + oldKeyboardSetting);
        }
    }

    @Test public void landscapeImeKeepsCursorAndSendVisibleAndBackClosesKeyboardFirst() throws Exception {
        assumeTrue("Keyboard geometry fixture requires an isolated emulator",
                "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        String oldKeyboardSetting = shell("settings get secure show_ime_with_hard_keyboard").trim();
        assertTrue("Unexpected hardware-keyboard setting", "null".equals(oldKeyboardSetting)
                || "0".equals(oldKeyboardSetting) || "1".equals(oldKeyboardSetting));
        try {
            enableSoftwareKeyboard();
            scenario.onActivity(activity -> activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            await(activity -> activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE,
                    "Fixture did not enter landscape");
            await(activity -> DRAFT.equals(input(activity).getText().toString()), "Rotated draft did not restore");
            settleInput();
            showMultilineKeyboard();
            await(AiChatLayoutTest::imeVisible, "Landscape keyboard did not open");
            settleInput();
            scenario.onActivity(activity -> {
                assertEquals(View.VISIBLE, tagged(activity, "chat_settings").getVisibility());
                assertComposerAboveKeyboard(activity);
                activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input(activity).getWindowToken(), 0);
            });
            await(activity -> !imeVisible(activity), "Landscape keyboard did not close");
            tapQuestion();
            showMultilineKeyboard();
            await(AiChatLayoutTest::imeVisible, "Landscape thread keyboard did not open");
            settleInput();
            scenario.onActivity(activity -> {
                assertEquals(View.GONE, tagged(activity, "chat_settings").getVisibility());
                assertComposerAboveKeyboard(activity);
            });
            saveScreenshot("landscape-ime");
            assertFirstBackClosesKeyboardThenReturnsToSettings();
            assertEquals(0, transport.requests.get());
        } catch (AssertionError failure) {
            recordFailureScreenshot("landscape-failure", failure);
            throw failure;
        } finally {
            scenario.onActivity(activity -> {
                activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input(activity).getWindowToken(), 0);
                activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            });
            if ("null".equals(oldKeyboardSetting)) shell("settings delete secure show_ime_with_hard_keyboard");
            else shell("settings put secure show_ime_with_hard_keyboard " + oldKeyboardSetting);
        }
    }

    @Test public void streamingPreservesPositionWhileReadingOlderHistoryAndAfterRecreation() throws Exception {
        JSONObject longHistory = store.state();
        JSONArray entries = longHistory.getJSONArray("messages");
        for (int i = 0; i < 35; i++) entries.put(new JSONObject().put("role", i % 2 == 0 ? "user" : "assistant")
                .put("content", "Earlier history entry " + i + ". " + "Synthetic history paragraph for scrolling. ".repeat(12)));
        longHistory.getJSONObject("run").put("status", "running").put("phase", "answering").put("text", "Initial streaming tail");
        JSONObject initialHistory = longHistory;
        scenario.onActivity(activity -> activity.changed(initialHistory, "Streaming synthetic history"));
        instrumentation.waitForIdleSync();
        tapQuestion();
        instrumentation.waitForIdleSync();
        scenario.onActivity(activity -> {
            ScrollView scroll = (ScrollView) tagged(activity, "chat_scroll");
            scroll.scrollTo(0, scroll.getChildAt(0).getHeight() / 3);
        });
        instrumentation.waitForIdleSync();
        AtomicInteger originalY = new AtomicInteger();
        scenario.onActivity(activity -> {
            ScrollView scroll = (ScrollView) tagged(activity, "chat_scroll");
            assertTrue("History fixture must extend above and below the current viewport",
                    scroll.canScrollVertically(-1) && scroll.canScrollVertically(1));
            originalY.set(scroll.getScrollY());
        });
        for (int i = 1; i <= 3; i++) {
            JSONObject update = new JSONObject(longHistory.toString());
            String text = "Streaming update " + i + ". " + "New response content. ".repeat(i * 15);
            update.getJSONObject("run").put("text", text);
            scenario.onActivity(activity -> activity.changed(update, "Streaming synthetic history"));
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> {
                assertNotNull(findText(tagged(activity, "chat_messages"), text));
                assertEquals("Streaming must not jump away from older history being read", originalY.get(),
                        tagged(activity, "chat_scroll").getScrollY());
            });
            longHistory = update;
        }
        // Save the same synthetic snapshot for the manager's recreation callback.
        Field state = AiChatManager.class.getDeclaredField("state"); state.setAccessible(true);
        Field lock = AiChatManager.class.getDeclaredField("lock"); lock.setAccessible(true);
        synchronized (lock.get(manager)) { store.saveState(longHistory); state.set(manager, longHistory); }
        scenario.recreate();
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.VISIBLE
                        && tagged(activity, "chat_scroll").getScrollY() == originalY.get(),
                "Recreation lost the position while reading older history");
        assertEquals(0, transport.requests.get());
    }

    private void assertFirstBackClosesKeyboardThenReturnsToSettings() {
        pressSystemBack();
        await(activity -> !imeVisible(activity), "First Back did not close the keyboard");
        settleInput();
        scenario.onActivity(activity -> {
            assertEquals("First Back must keep the conversation open", View.VISIBLE,
                    tagged(activity, "chat_thread_header").getVisibility());
            assertEquals(View.GONE, tagged(activity, "chat_settings").getVisibility());
        });
        pressSystemBack();
        await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.GONE,
                "Second Back did not return to chat settings");
    }

    private void pressSystemBack() {
        settleInput();
        try { assertEquals("System Back command returned an error", "", shell("input keyevent 4").trim()); }
        catch (Exception failure) { throw new AssertionError("System Back command failed", failure); }
        instrumentation.waitForIdleSync();
    }

    private void settleInput() {
        instrumentation.waitForIdleSync();
        try { instrumentation.getUiAutomation().waitForIdle(200, 5000); }
        catch (TimeoutException failure) { throw new AssertionError("Window/input state did not become idle", failure); }
    }

    private void saveScreenshot(String name) throws Exception {
        File cache = instrumentation.getTargetContext().getExternalCacheDir();
        Bitmap screenshot = instrumentation.getUiAutomation().takeScreenshot();
        if (screenshot == null) return;
        try {
            if (cache == null) return;
            File destination = new File(cache, "ai-chat-layout-" + name + ".png");
            try (FileOutputStream output = new FileOutputStream(destination)) { screenshot.compress(Bitmap.CompressFormat.PNG, 100, output); }
            Log.i("AiChatLayoutTest", "Synthetic UI screenshot: " + destination.getAbsolutePath());
        } finally { screenshot.recycle(); }
    }

    private void recordFailureScreenshot(String name, AssertionError failure) {
        try { saveScreenshot(name + "-api" + Build.VERSION.SDK_INT); }
        catch (Exception screenshotFailure) { failure.addSuppressed(screenshotFailure); }
        try {
            File cache = instrumentation.getTargetContext().getExternalCacheDir();
            if (cache != null) try (FileOutputStream output = new FileOutputStream(new File(cache,
                    "ai-chat-layout-" + name + "-api" + Build.VERSION.SDK_INT + ".txt"))) {
                output.write(shell("dumpsys input_method").getBytes(StandardCharsets.UTF_8));
                output.write(shell("dumpsys window displays").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception diagnosticFailure) { failure.addSuppressed(diagnosticFailure); }
    }

    private void showMultilineKeyboard() {
        scenario.onActivity(activity -> {
            EditText editor = input(activity);
            editor.setText("A multiline draft\nSecond line\nThird line\nFourth line\nFifth line\nSixth line\nSeventh line\nThe cursor must stay visible here.");
            editor.setSelection(editor.length());
            editor.requestFocus();
        });
        // After rotation, RESUMED/focused can precede the new editor becoming the IME's served view.
        await(activity -> input(activity).hasWindowFocus() && input(activity).hasFocus()
                        && activity.getSystemService(InputMethodManager.class).isActive(input(activity)),
                "The focused editor did not become the IME's served view");
        settleInput();
        AtomicReference<Rect> target = new AtomicReference<>();
        scenario.onActivity(activity -> {
            EditText editor = input(activity);
            Rect visible = new Rect();
            assertTrue("The editor must be a visible touch target", editor.getGlobalVisibleRect(visible));
            target.set(visible);
        });
        injectTouch(target.get());
        scenario.onActivity(activity -> input(activity).setSelection(input(activity).length()));
    }

    private void enableSoftwareKeyboard() throws Exception {
        shell("settings put secure show_ime_with_hard_keyboard 1");
        assertEquals("1", shell("settings get secure show_ime_with_hard_keyboard").trim());
        // AOSP IME caches this setting: UNKNOWN=0, FALSE=1, TRUE=2. Its observer can lag the
        // settings provider, leaving an empty IME window even after a show request succeeds.
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < deadline) {
            if (shell("dumpsys input_method").contains("mShowImeWithHardKeyboard=2")) {
                settleInput();
                return;
            }
            SystemClock.sleep(40);
        }
        fail("The emulator's AOSP keyboard did not observe its hardware-keyboard visibility setting");
    }

    private static void assertComposerAboveKeyboard(AiChatActivity activity) {
        View root = tagged(activity, "chat_root");
        WindowInsets insets = root.getRootWindowInsets();
        assertNotNull(insets);
        assertTrue("A real, nonzero software keyboard must be present during the geometry check", imeVisible(activity));
        int keyboardTop = activity.getWindowManager().getCurrentWindowMetrics().getBounds().bottom
                - insets.getInsets(WindowInsets.Type.ime()).bottom;
        for (String tag : new String[]{"chat_input", "chat_send"}) {
            View view = tagged(activity, tag);
            Rect visible = new Rect();
            assertTrue(tag + " must remain visible", view.getGlobalVisibleRect(visible));
            Log.i("AiChatLayoutTest", tag + " visible=" + visible + ", fullHeight=" + view.getHeight()
                    + ", keyboardTop=" + keyboardTop + ", imeBottom=" + insets.getInsets(WindowInsets.Type.ime()).bottom
                    + ", rootHeight=" + root.getHeight() + ", rootBottomPadding=" + root.getPaddingBottom());
            assertEquals(tag + " must not be clipped", view.getHeight(), visible.height());
            int[] location = new int[2]; view.getLocationOnScreen(location);
            assertTrue(tag + " must be above the keyboard", location[1] + view.getHeight() <= keyboardTop + 2);
        }
        EditText editor = input(activity);
        Layout layout = editor.getLayout();
        assertNotNull(layout);
        int[] location = new int[2]; editor.getLocationOnScreen(location);
        int cursorBottom = location[1] + editor.getExtendedPaddingTop()
                + layout.getLineBottom(layout.getLineForOffset(editor.getSelectionEnd())) - editor.getScrollY();
        assertTrue("The typed cursor line must stay within the editor", cursorBottom <= location[1] + editor.getHeight() + 2);
        assertTrue("The typed cursor line must stay above the keyboard", cursorBottom <= keyboardTop + 2);
    }

    private void tapQuestion() {
        scenario.onActivity(activity -> {
            View message = findText(tagged(activity, "chat_messages"), QUESTION);
            assertNotNull(message);
            message.requestRectangleOnScreen(new Rect(0, 0, message.getWidth(), message.getHeight()), true);
        });
        instrumentation.waitForIdleSync();
        // Insets report the target visibility before the IME's input surface has finished animating.
        // Wait for a quiet UI before taking coordinates, then use shell-backed input injection.
        settleInput();
        AtomicReference<Rect> target = new AtomicReference<>();
        scenario.onActivity(activity -> {
            Rect rectangle = new Rect();
            assertTrue(findText(tagged(activity, "chat_messages"), QUESTION).getGlobalVisibleRect(rectangle));
            target.set(rectangle);
        });
        Rect rectangle = target.get();
        injectTouch(rectangle);
        try {
            await(activity -> tagged(activity, "chat_thread_header").getVisibility() == View.VISIBLE,
                    "Actual message-text tap did not open the full-screen conversation");
        } catch (AssertionError failure) {
            recordFailureScreenshot("tap-failure", failure);
            scenario.onActivity(activity -> Log.e("AiChatLayoutTest", "Failed tap at " + rectangle
                    + "; root=" + tagged(activity, "chat_root").getWidth() + "x" + tagged(activity, "chat_root").getHeight()
                    + "; scrollY=" + tagged(activity, "chat_scroll").getScrollY()
                    + "; imeVisible=" + imeVisible(activity)));
            throw failure;
        }
    }

    private void injectTouch(Rect rectangle) {
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, rectangle.centerX(), rectangle.centerY(), 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        MotionEvent up = null;
        try {
            assertTrue(instrumentation.getUiAutomation().injectInputEvent(down, true));
            SystemClock.sleep(30);
            up = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, rectangle.centerX(), rectangle.centerY(), 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue(instrumentation.getUiAutomation().injectInputEvent(up, true));
        }
        finally { down.recycle(); if (up != null) up.recycle(); }
    }

    private void await(Predicate<AiChatActivity> condition, String failure) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<Boolean> success = new AtomicReference<>(false);
            scenario.onActivity(activity -> success.set(condition.test(activity)));
            if (success.get()) return;
            SystemClock.sleep(40);
        }
        fail(failure);
    }

    private static boolean imeVisible(AiChatActivity activity) {
        WindowInsets insets = tagged(activity, "chat_root").getRootWindowInsets();
        int minimumKeyboard = Math.round(80 * activity.getResources().getDisplayMetrics().density);
        return insets != null && insets.isVisible(WindowInsets.Type.ime())
                && insets.getInsets(WindowInsets.Type.ime()).bottom > minimumKeyboard;
    }
    private static EditText input(AiChatActivity activity) { return (EditText) tagged(activity, "chat_input"); }
    private static View tagged(AiChatActivity activity, String tag) {
        View found = activity.getWindow().getDecorView().findViewWithTag(tag);
        assertNotNull("Missing view tag " + tag, found);
        return found;
    }
    private static TextView findText(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            TextView found = findText(((ViewGroup) root).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }
    private static boolean contains(byte[] bytes, byte[] needle) {
        for (int i = 0; i <= bytes.length - needle.length; i++) {
            int j = 0;
            while (j < needle.length && bytes[i + j] == needle[j]) j++;
            if (j == needle.length) return true;
        }
        return false;
    }
    private String shell(String command) throws Exception {
        try (ParcelFileDescriptor descriptor = instrumentation.getUiAutomation().executeShellCommand(command);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int read;
            while ((read = input.read(buffer)) >= 0) if (read > 0) output.write(buffer, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
    private static JSONObject syntheticState() throws Exception {
        String run = AiChatProtocol.id();
        JSONArray sources = new JSONArray().put(new JSONObject().put("id", "S1")
                .put("url", "https://example.org/synthetic").put("title", SOURCE_TITLE));
        return new JSONObject().put("schema", 1).put("session_id", AiChatProtocol.id())
                .put("draft", DRAFT).put("preset", "general").put("model", "fixture-model")
                .put("vision_model", "fixture-vision").put("web", false)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", QUESTION))
                        .put(new JSONObject().put("role", "assistant").put("content", ANSWER).put("run_id", run).put("sources", sources)))
                .put("run", new JSONObject().put("id", run).put("status", "completed").put("phase", "completed")
                        .put("text", ANSWER).put("sources", sources));
    }
    private static final class OfflineTransport implements AiChatManager.Transport {
        final AtomicInteger acquires = new AtomicInteger(), releases = new AtomicInteger(), requests = new AtomicInteger();
        @Override public boolean ready() { return false; }
        @Override public String request(String json, int fd) {
            requests.incrementAndGet();
            throw new AssertionError("Layout fixture must never contact a PC");
        }
        @Override public void cancel(String id) { }
        @Override public void acquire(String lease) { acquires.incrementAndGet(); }
        @Override public void release(String lease) { releases.incrementAndGet(); }
    }
}
