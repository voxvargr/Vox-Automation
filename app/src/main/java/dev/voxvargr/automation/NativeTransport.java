package dev.voxvargr.automation;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import voxbridge.Node;
import voxbridge.Voxbridge;

/** Narrow metadata/owned-descriptor bridge. It never claims Android's VPN slot. */
public final class NativeTransport implements AutoCloseable {
    public interface State {
        byte[] read(String key) throws Exception;
        void write(String key, byte[] value) throws Exception;
    }
    public interface Callback {
        String onEvent(String kind, String payload) throws Exception;
    }
    private final Node node;
    private final ConnectivityManager connectivity;
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private boolean registered;
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { refreshNetwork(); }
        @Override public void onLost(Network network) { refreshNetwork(); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) { refreshNetwork(); }
    };

    public NativeTransport(Context context, State state, Callback callback) {
        if (Build.VERSION.SDK_INT < 26) throw new UnsupportedOperationException("Embedded transport requires Android 8 or later");
        Context app = context.getApplicationContext();
        File directory = new File(app.getNoBackupFilesDir(), "embedded-tailscale/node");
        String defaultName = "vox-" + Build.MODEL.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        String hostname = app.getSharedPreferences("vox_automation", Context.MODE_PRIVATE).getString("vox_node_name", defaultName);
        node = Voxbridge.newNode(directory.getAbsolutePath(), hostname, new voxbridge.State() {
            @Override public byte[] read(String key) throws Exception { return state.read(key); }
            @Override public void write(String key, byte[] value) throws Exception { state.write(key, value); }
        }, new voxbridge.Callback() {
            @Override public String onEvent(String kind, String payload) throws Exception { return callback.onEvent(kind, payload); }
        });
        connectivity = app.getSystemService(ConnectivityManager.class);
    }

    /** Starts without waiting for enrollment or network readiness. */
    public String start() {
        if (Build.VERSION.SDK_INT < 26) return "{\"ok\":false,\"error\":\"unsupported_android_version\"}";
        if (closed) return "{\"ok\":false,\"error\":\"closed\"}";
        publishNetwork();
        if (connectivity != null && !registered) {
            try { connectivity.registerDefaultNetworkCallback(networkCallback); registered = true; }
            catch (RuntimeException ignored) { /* Status remains useful when connectivity monitoring is unavailable. */ }
        }
        return node.start();
    }
    /** Worker-thread calls for commands that wait for network/local API responses. */
    public String command(String json) { return node.command(json); }
    /** Native owns and closes ownedFd on every completion, failure and cancel path. */
    public void sendFile(String id, String target, String name, long size, int ownedFd, boolean rack) { node.sendFileWithRecovery(id, target, name, size, ownedFd, rack); }
    /** Copies a completed private spool file without deleting it; call on a worker. */
    public String receiveFile(String spoolName, int ownedFd) { return node.receiveFile(spoolName, ownedFd); }
    /** Bounded call-worker HTTP exchange; native always adopts and closes ownedFd when non-negative. */
    public String callRequest(String requestJson, int ownedFd) {
        return node.callRequest(requestJson, ownedFd);
    }
    /** Private chat HTTP/SSE exchange; native adopts and closes every non-negative ownedFd. */
    public String chatRequest(String requestJson, int ownedFd) {
        return node.chatRequest(requestJson, ownedFd);
    }
    public void cancel(String id) { node.cancel(id); }
    private void refreshNetwork() { if (!closed) { try { networkExecutor.execute(this::publishNetwork); } catch (RuntimeException ignored) { } } }
    private void publishNetwork() {
        if (closed) return;
        try {
            JSONArray interfaces = new JSONArray();
            Enumeration<NetworkInterface> values = NetworkInterface.getNetworkInterfaces();
            while (values != null && values.hasMoreElements()) {
                NetworkInterface value = values.nextElement();
                int flags = 0;
                if (value.isUp()) flags |= 1 | 32;
                if (value.isLoopback()) flags |= 4;
                if (value.isPointToPoint()) flags |= 8;
                if (value.supportsMulticast()) flags |= 16;
                JSONArray addresses = new JSONArray();
                for (InterfaceAddress address : value.getInterfaceAddresses()) {
                    String ip = address.getAddress().getHostAddress();
                    if (ip == null) continue;
                    int scope = ip.indexOf('%');
                    if (scope >= 0) ip = ip.substring(0, scope);
                    addresses.put(ip + "/" + address.getNetworkPrefixLength());
                }
                interfaces.put(new JSONObject().put("name", value.getName()).put("index", value.getIndex()).put("mtu", value.getMTU()).put("flags", flags).put("addresses", addresses));
            }
            String defaultInterface = "", gateway = "";
            if (connectivity != null) {
                Network active = connectivity.getActiveNetwork();
                LinkProperties properties = active == null ? null : connectivity.getLinkProperties(active);
                if (properties != null) {
                    defaultInterface = properties.getInterfaceName();
                    for (RouteInfo route : properties.getRoutes()) {
                        if (route.isDefaultRoute() && route.getGateway() != null && !route.getGateway().isAnyLocalAddress()) { gateway = route.getGateway().getHostAddress(); break; }
                    }
                }
            }
            node.command(new JSONObject().put("op", "network").put("interfaces", interfaces).put("defaultInterface", defaultInterface == null ? "" : defaultInterface).put("gateway", gateway == null ? "" : gateway).toString());
        } catch (Exception ignored) {
            // Failed snapshots do not erase the most recent usable interface data.
        }
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        if (registered && connectivity != null) { try { connectivity.unregisterNetworkCallback(networkCallback); } catch (RuntimeException ignored) { } }
        networkExecutor.shutdownNow();
        node.close();
    }
}
