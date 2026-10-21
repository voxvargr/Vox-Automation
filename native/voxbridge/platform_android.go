package voxbridge

import (
	"os"
	"path/filepath"
	"tailscale.com/net/netmon"
)

// Android app processes have no normal HOME and cannot write /tmp. Upstream
// logpolicy still chooses its state directory even with log uploads omitted.
// Use its supported TS_LOGS_DIR override and Android's upstream XDG pattern.
func preparePlatformStorage(root string) error {
	for variable, child := range map[string]string{"TS_LOGS_DIR": "logs", "XDG_CACHE_HOME": "cache", "XDG_CONFIG_HOME": "config", "TMPDIR": "tmp"} {
		path := filepath.Join(root, child)
		if err := os.MkdirAll(path, 0700); err != nil {
			return err
		}
		if err := os.Setenv(variable, path); err != nil {
			return err
		}
	}
	return nil
}

func setAndroidRoute(name, gateway string) {
	netmon.UpdateLastKnownDefaultRouteInterface(name)
	netmon.UpdateLastKnownDefaultGateway(gateway)
}
