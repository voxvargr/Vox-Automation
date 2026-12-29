package dev.voxvargr.automation;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import com.topjohnwu.superuser.ipc.RootService;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** App-side adapter. Root and Shizuku are explicitly selected; neither falls back to the other. */
public final class PixelLightBridge implements PixelLightOutput {
    public interface Listener {
        void onConnected(JSONObject probe);
        void onDisconnected(String reason);
        void onSignal(long generation, String kind, String state);
    }
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile ExecutorService inspection = newInspectionExecutor();
    private final IBinder owner = new Binder();
    private volatile IPixelLightService service;
    private volatile Listener listener;
    private volatile long generation;
    private volatile int epoch;
    private ServiceConnection connection;
    private Shizuku.UserServiceArgs shizukuArgs;
    private String access;
    private Runnable connectTimeout;

    public PixelLightBridge(Context context) { this.context = context.getApplicationContext(); }

    public void bind(String requestedAccess, Listener target) {
        if (!"root".equals(requestedAccess) && !"shizuku".equals(requestedAccess)) {
            target.onDisconnected("Choose root or Shizuku access"); return;
        }
        if (Build.VERSION.SDK_INT < 37) {
            target.onDisconnected("Pixel ring lighting requires Android 17 or later"); return;
        }
        final int attempt;
        synchronized (this) {
            if (connection != null || service != null) {
                target.onDisconnected("Close the current lighting connection first"); return;
            }
            listener = target;
            access = requestedAccess;
            if (inspection.isShutdown()) inspection = newInspectionExecutor();
            attempt = ++epoch;
        }
        main.post(() -> connectOnMain(attempt, requestedAccess));
    }

    private void connectOnMain(int attempt, String selected) {
        if (epoch != attempt) return;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                synchronized (PixelLightBridge.this) {
                    if (epoch != attempt) return;
                    service = IPixelLightService.Stub.asInterface(binder);
                }
                try { binder.linkToDeath(() -> disconnected(attempt, "Privileged lighting service stopped"), 0); }
                catch (RemoteException error) { disconnected(attempt, "Privileged lighting service stopped"); return; }
                try {
                    inspection.execute(() -> {
                        if (epoch != attempt) return;
                        JSONObject result = call(IPixelLightService::probe);
                        Listener current = listener;
                        if (epoch == attempt && current != null) current.onConnected(result);
                    });
                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    if (epoch == attempt) disconnected(attempt, "Lighting inspection stopped");
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                disconnected(attempt, "Privileged lighting service disconnected");
            }
            @Override public void onBindingDied(ComponentName name) {
                disconnected(attempt, "Privileged lighting binding expired");
            }
            @Override public void onNullBinding(ComponentName name) {
                disconnected(attempt, "Privileged lighting service returned no connection");
            }
        };
        try {
            if ("root".equals(selected)) {
                RootService.bind(new Intent(context, PixelLightRootService.class), connection);
            } else {
                if (!Shizuku.pingBinder()) {
                    disconnected(attempt, "Start Shizuku, then inspect the lights again"); return;
                }
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    disconnected(attempt, "Grant Vox access in Shizuku, then inspect the lights again"); return;
                }
                int user = android.os.Process.myUid() / 100_000;
                int version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
                shizukuArgs = new Shizuku.UserServiceArgs(new ComponentName(context, PixelLightShizukuService.class))
                        .daemon(false).tag(context.getPackageName() + ".pixel_lights.u" + user)
                        .processNameSuffix("pixel_lights_u" + user).version(version).debuggable(false);
                Shizuku.bindUserService(shizukuArgs, connection);
            }
            connectTimeout = () -> {
                if (epoch == attempt && service == null) disconnected(attempt, "Lighting access did not connect; check the selected provider");
            };
            main.postDelayed(connectTimeout, 20_000);
        } catch (Throwable error) {
            disconnected(attempt, "Lighting access failed: " + error.getClass().getSimpleName());
        }
    }

    /** Invoke these synchronous methods only from the coordinator's background worker. */
    public JSONObject open(long requestedGeneration) {
        JSONObject result = call(remote -> remote.openSession(owner, requestedGeneration));
        if (result.optBoolean("ok")) generation = requestedGeneration;
        return result;
    }

    public JSONObject apply(long requestedGeneration, JSONObject effect) {
        return call(remote -> remote.applyEffect(requestedGeneration, effect == null ? "" : effect.toString()));
    }

    public JSONObject applyAmbient(long requestedGeneration, JSONObject effect) {
        return call(remote -> remote.applyAmbient(requestedGeneration, effect == null ? "" : effect.toString()));
    }

    public JSONObject applyWithAmbient(long requestedGeneration, JSONObject foreground, JSONObject ambient) {
        return call(remote -> remote.applyWithAmbient(requestedGeneration,
                foreground == null ? "" : foreground.toString(), ambient == null ? "" : ambient.toString()));
    }

    public JSONObject stop(long requestedGeneration) { return call(remote -> remote.stop(requestedGeneration)); }

    /** Invoked only by the explicitly labelled physical finite-expiry acceptance test. */
    public void terminateForTest(long requestedGeneration) {
        IPixelLightService remote = service;
        if (remote == null) return;
        final int attempt = epoch;
        try { remote.terminateForTest(requestedGeneration); }
        catch (RemoteException expected) { disconnected(attempt, "Helper exited for the finite-expiry test"); }
    }

    public JSONObject stock(JSONObject expected, boolean disable) {
        return call(remote -> remote.updateStockSettings(expected == null ? "{}" : expected.toString(), disable));
    }

    public void detectors(long requestedGeneration, boolean camera, boolean microphone, boolean gemini) {
        IPixelLightService remote = service;
        if (remote == null) return;
        final int attempt = epoch;
        try {
            remote.detectors(requestedGeneration, camera, microphone, gemini, new IPixelLightSignals.Stub() {
                @Override public void onSignal(long value, String kind, String state) {
                    Listener target = listener;
                    if (epoch == attempt && generation == value && target != null) target.onSignal(value, kind, state);
                }
            });
        } catch (RemoteException error) { disconnected(attempt, "Lighting detector connection stopped"); }
    }

    public void close() {
        IPixelLightService remote;
        ServiceConnection oldConnection;
        Shizuku.UserServiceArgs oldArgs;
        String oldAccess;
        synchronized (this) {
            ++epoch;
            clearConnectTimeout();
            inspection.shutdownNow();
            listener = null;
            remote = service;
            service = null;
            oldConnection = connection;
            connection = null;
            oldArgs = shizukuArgs;
            shizukuArgs = null;
            oldAccess = access;
        }
        if (remote != null) {
            try { if (generation > 0) remote.close(generation); } catch (RemoteException ignored) { }
            try { remote.destroy(); } catch (RemoteException ignored) { }
        }
        generation = 0;
        main.post(() -> unbind(oldAccess, oldArgs, oldConnection));
    }

    private void disconnected(int attempt, String reason) {
        Listener target;
        ServiceConnection oldConnection;
        Shizuku.UserServiceArgs oldArgs;
        String oldAccess;
        synchronized (this) {
            if (attempt != epoch) return;
            ++epoch;
            clearConnectTimeout();
            inspection.shutdownNow();
            target = listener;
            listener = null;
            service = null;
            generation = 0;
            oldConnection = connection; connection = null;
            oldArgs = shizukuArgs; shizukuArgs = null;
            oldAccess = access;
        }
        main.post(() -> unbind(oldAccess, oldArgs, oldConnection));
        if (target != null) target.onDisconnected(reason);
    }

    private static void unbind(String access, Shizuku.UserServiceArgs args, ServiceConnection connection) {
        if (connection == null) return;
        try {
            if ("root".equals(access)) RootService.unbind(connection);
            else if (args != null) Shizuku.unbindUserService(args, connection, true);
        } catch (Throwable ignored) { }
    }

    private interface RemoteCall { String run(IPixelLightService service) throws RemoteException; }

    private void clearConnectTimeout() {
        if (connectTimeout != null) main.removeCallbacks(connectTimeout);
        connectTimeout = null;
    }

    private static ExecutorService newInspectionExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "VoxPixelLightBind"); thread.setDaemon(true); return thread;
        });
    }
    private JSONObject call(RemoteCall operation) {
        final int attempt = epoch;
        IPixelLightService remote = service;
        if (remote == null) return failure("not_connected");
        try {
            String result = operation.run(remote);
            if (result == null || result.length() > 32_768) return failure("invalid_helper_response");
            return new JSONObject(result);
        } catch (RemoteException error) {
            disconnected(attempt, "Privileged lighting connection stopped");
            return failure("connection_stopped");
        } catch (Exception error) { return failure("invalid_helper_response"); }
    }

    private static JSONObject failure(String status) {
        JSONObject result = new JSONObject();
        try { result.put("ok", false).put("status", status); } catch (Exception ignored) { }
        return result;
    }
}
