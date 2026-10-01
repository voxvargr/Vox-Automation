package dev.voxvargr.automation;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.ScanResult;
import android.os.Build;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class WifiFingerprint {
    final String ssid;
    final String bssid;
    final int levelDbm;
    final long observedElapsedRealtimeMs;

    WifiFingerprint(String ssid, String bssid) {
        this(ssid, bssid, Integer.MIN_VALUE, 0L);
    }

    WifiFingerprint(String ssid, String bssid, int levelDbm) {
        this(ssid, bssid, levelDbm, 0L);
    }

    WifiFingerprint(String ssid, String bssid, int levelDbm, long observedElapsedRealtimeMs) {
        this.ssid = normalizeSsid(ssid);
        this.bssid = normalizeBssid(bssid);
        this.levelDbm = levelDbm;
        this.observedElapsedRealtimeMs = observedElapsedRealtimeMs;
    }

    static WifiFingerprint current(Context context) {
        if (!hasPermission(context)) {
            return empty();
        }
        WifiFingerprint fromNetwork = currentFromConnectivity(context);
        if (fromNetwork.usable()) {
            return fromNetwork;
        }
        return currentFromWifiManager(context);
    }

    static WifiFingerprint empty() {
        return new WifiFingerprint("", "");
    }

    static boolean requestScan(Context context) {
        WifiManager manager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (manager == null || !hasScanPermission(context)) {
            return false;
        }
        try {
            return manager.startScan();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static List<WifiFingerprint> visible(Context context) {
        return visible(context, Long.MAX_VALUE);
    }

    @SuppressLint("MissingPermission")
    static List<WifiFingerprint> visible(Context context, long maxAgeMs) {
        ArrayList<WifiFingerprint> networks = new ArrayList<>();
        WifiManager manager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (manager == null || !hasScanPermission(context)) {
            return networks;
        }
        try {
            Set<String> seen = new HashSet<>();
            for (ScanResult result : manager.getScanResults()) {
                WifiFingerprint wifi = fromScanResult(result);
                if (!wifi.usable()) {
                    continue;
                }
                if (!wifi.isFresh(maxAgeMs)) {
                    continue;
                }
                String key = wifi.bssid.length() > 0 ? wifi.bssid : wifi.ssid;
                if (seen.add(key)) {
                    networks.add(wifi);
                }
            }
        } catch (RuntimeException ignored) {
        }
        Collections.sort(networks,
                (left, right) -> Integer.compare(right.levelDbm, left.levelDbm));
        return networks;
    }

    static List<WifiFingerprint> savedNetworks(Context context) {
        LinkedHashSet<String> ssids = new LinkedHashSet<>();
        RootShell.ShellResult result = new RootShell().run("cmd wifi list-networks", 5000);
        if (!result.success) {
            AutomationPrefs.log(context, "Saved Wi-Fi list failed: " + result.output);
            return new ArrayList<>();
        }
        for (String rawLine : result.output.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.length() == 0
                    || line.startsWith("Network Id")
                    || line.startsWith("Saved networks")) {
                continue;
            }
            String[] parts = line.split("\\s+");
            if (parts.length < 3 || !parts[0].matches("\\d+")) {
                continue;
            }
            int securityStart = line.lastIndexOf(parts[parts.length - 1]);
            int ssidStart = line.indexOf(parts[1]);
            if (ssidStart < 0 || securityStart <= ssidStart) {
                continue;
            }
            String ssid = normalizeSsid(line.substring(ssidStart, securityStart).trim());
            if (ssid.length() > 0) {
                ssids.add(ssid);
            }
        }
        ArrayList<WifiFingerprint> networks = new ArrayList<>();
        for (String ssid : ssids) {
            networks.add(new WifiFingerprint(ssid, ""));
        }
        return networks;
    }

    boolean usable() {
        return ssid.length() > 0 || bssid.length() > 0;
    }

    boolean isFresh(long maxAgeMs) {
        if (maxAgeMs == Long.MAX_VALUE || observedElapsedRealtimeMs <= 0L) {
            return true;
        }
        return SystemClock.elapsedRealtime() - observedElapsedRealtimeMs <= maxAgeMs;
    }

    boolean matches(Place place) {
        if (place == null || !usable()) {
            return false;
        }
        String placeBssid = normalizeBssid(place.wifiBssid);
        if (bssid.length() > 0 && placeBssid.length() > 0 && bssid.equals(placeBssid)) {
            return true;
        }
        String placeSsid = normalizeSsid(place.wifiSsid);
        return ssid.length() > 0 && placeSsid.length() > 0 && ssid.equals(placeSsid);
    }

    boolean sameNetwork(WifiFingerprint other) {
        if (other == null || !usable() || !other.usable()) {
            return false;
        }
        if (bssid.length() > 0 && other.bssid.length() > 0) {
            return bssid.equals(other.bssid);
        }
        return ssid.length() > 0 && other.ssid.length() > 0 && ssid.equals(other.ssid);
    }

    String label() {
        if (ssid.length() > 0 && bssid.length() > 0) {
            return ssid + " / " + bssid + signalSuffix();
        }
        if (ssid.length() > 0) {
            return ssid + signalSuffix();
        }
        return bssid + signalSuffix();
    }

    private static WifiFingerprint currentFromConnectivity(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return empty();
        }
        ConnectivityManager manager =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return empty();
        }
        try {
            Network network = manager.getActiveNetwork();
            if (network == null) {
                return empty();
            }
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities == null
                    || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || !(capabilities.getTransportInfo() instanceof WifiInfo)) {
                return empty();
            }
            WifiInfo info = (WifiInfo) capabilities.getTransportInfo();
            return fromInfo(info);
        } catch (RuntimeException e) {
            return empty();
        }
    }

    @SuppressWarnings("deprecation")
    private static WifiFingerprint currentFromWifiManager(Context context) {
        WifiManager manager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (manager == null) {
            return empty();
        }
        try {
            return fromInfo(manager.getConnectionInfo());
        } catch (RuntimeException e) {
            return empty();
        }
    }

    private static WifiFingerprint fromInfo(WifiInfo info) {
        if (info == null) {
            return empty();
        }
        return new WifiFingerprint(info.getSSID(), info.getBSSID(), info.getRssi(),
                SystemClock.elapsedRealtime());
    }

    @SuppressWarnings("deprecation")
    private static WifiFingerprint fromScanResult(ScanResult result) {
        if (result == null) {
            return empty();
        }
        String ssid = result.SSID;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && result.getWifiSsid() != null) {
            ssid = result.getWifiSsid().toString();
        }
        return new WifiFingerprint(ssid, result.BSSID, result.level, result.timestamp / 1000L);
    }

    private static boolean hasPermission(Context context) {
        boolean location = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean nearbyWifi = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)
                == PackageManager.PERMISSION_GRANTED;
        return location && nearbyWifi;
    }

    private static boolean hasScanPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                && hasPermission(context);
    }

    private static String normalizeSsid(String value) {
        if (value == null) {
            return "";
        }
        String clean = value.trim();
        if (clean.startsWith("\"") && clean.endsWith("\"") && clean.length() >= 2) {
            clean = clean.substring(1, clean.length() - 1);
        }
        if (clean.equalsIgnoreCase(WifiManager.UNKNOWN_SSID)
                || clean.equalsIgnoreCase("<unknown ssid>")) {
            return "";
        }
        return clean;
    }

    private static String normalizeBssid(String value) {
        if (value == null) {
            return "";
        }
        String clean = value.trim().toLowerCase(Locale.US);
        if (clean.equals("02:00:00:00:00:00")
                || clean.equals("00:00:00:00:00:00")
                || clean.equals("ff:ff:ff:ff:ff:ff")) {
            return "";
        }
        return clean;
    }

    private String signalSuffix() {
        if (levelDbm == Integer.MIN_VALUE) {
            return "";
        }
        return "  " + levelDbm + " dBm";
    }
}
