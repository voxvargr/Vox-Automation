package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

final class VpnPrivateDnsController {
    private static final String MODE_OFF = "off";
    private static final String MODE_HOSTNAME = "hostname";
    private static final long ROOT_TIMEOUT_MS = 5000L;

    private VpnPrivateDnsController() {
    }

    static void handleVpnState(Context context, boolean vpnActive, String reason) {
        handleVpnState(context, vpnActive, reason, false);
    }

    private static void handleVpnState(
            Context context,
            boolean vpnActive,
            String reason,
            boolean forceInactiveRestore
    ) {
        Context appContext = context.getApplicationContext();
        SharedPreferences prefs = AutomationPrefs.get(appContext);
        boolean wasActive = prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_ACTIVE, false);
        boolean managed = prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false);
        prefs.edit().putBoolean(AutomationPrefs.VPN_PRIVATE_DNS_ACTIVE, vpnActive).apply();

        if (!AutomationPrefs.enabled(appContext, AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false)) {
            return;
        }

        if (vpnActive) {
            if (!managed || wasActive != vpnActive) {
                setPrivateDnsMode(appContext, MODE_OFF, true, "VPN active from " + reason);
            }
        } else if (forceInactiveRestore || managed || wasActive != vpnActive) {
            setPrivateDnsMode(appContext, MODE_HOSTNAME, false, "VPN inactive from " + reason);
        }
    }

    static Result restoreIfManaged(Context context, String reason) {
        Context appContext = context.getApplicationContext();
        SharedPreferences prefs = AutomationPrefs.get(appContext);
        prefs.edit()
                .putBoolean(AutomationPrefs.VPN_PRIVATE_DNS_ACTIVE, false)
                .apply();
        if (!prefs.getBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, false)) {
            return new Result(true, "VPN Private DNS monitor stopped.");
        }
        return setPrivateDnsMode(appContext, MODE_HOSTNAME, false, "monitor disabled from " + reason);
    }

    static void applyCurrentVpnState(Context context, String reason) {
        handleVpnState(context, isVpnActive(context), reason, true);
    }

    static boolean isVpnActive(Context context) {
        ConnectivityManager manager = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return false;
        }
        try {
            Network[] networks = manager.getAllNetworks();
            for (Network network : networks) {
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                if (capabilities != null
                        && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static Result setPrivateDnsMode(Context context, String mode, boolean managed, String reason) {
        RootShell.ShellResult result = new RootShell().run(
                "settings put global private_dns_mode " + RootShell.quote(mode),
                ROOT_TIMEOUT_MS
        );
        if (result.success) {
            AutomationPrefs.get(context).edit()
                    .putBoolean(AutomationPrefs.VPN_PRIVATE_DNS_MANAGED, managed)
                    .apply();
            String label = MODE_OFF.equals(mode) ? "off" : "provider hostname";
            String message = reason + "; Private DNS set to " + label + ".";
            AutomationPrefs.log(context, message);
            return new Result(true, message);
        }
        String message = reason + "; Private DNS change failed: " + result.output;
        AutomationPrefs.log(context, message);
        return new Result(false, message);
    }

    static final class Result {
        final boolean success;
        final String message;

        Result(boolean success, String message) {
            this.success = success;
            this.message = message == null ? "" : message;
        }
    }
}
