package voxbridge

import "tailscale.com/tailcfg"

func stableNodeID(s string) tailcfg.StableNodeID { return tailcfg.StableNodeID(s) }
