package voxbridge

import (
	"context"
	"expvar"
	"io"
	"strings"
	"testing"
	"time"

	"tailscale.com/ipn/ipnstate"
	"tailscale.com/types/key"
)

func TestTransferPathUsesSelectedPeerOnly(t *testing.T) {
	peer := &ipnstate.PeerStatus{ID: stableNodeID("device"), Relay: "region"}
	st := &ipnstate.Status{Peer: map[key.NodePublic]*ipnstate.PeerStatus{{}: peer}}
	check := func(want string) {
		t.Helper()
		if got := transferPath(st, "device"); got != want {
			t.Fatalf("path %q, want %q", got, want)
		}
	}
	check("unknown")
	peer.Active = true
	check("relay")
	peer.CurAddr = "private"
	check("direct")
	peer.CurAddr = ""
	peer.PeerRelay = "private"
	check("peer-relay")
	if transferPath(st, "other") != "unknown" || transferPath(nil, "device") != "unknown" {
		t.Fatal("unrelated route")
	}
}

func TestTransferSpeedAndCounterScope(t *testing.T) {
	start := time.Now()
	var count expvar.Int
	count.Set(9)
	stats := &sendStats{started: start, last: start, retries: &count, initial: 7, path: "unknown"}
	ctx := context.Background()
	first := stats.sample(ctx, start.Add(time.Second), 1000, false)
	if first["bytesPerSecond"] != int64(1000) || first["tcpRetransmits"] != int64(2) {
		t.Fatal(first)
	}
	count.Set(0)
	stalled := stats.sample(ctx, start.Add(2*time.Second), 1000, false)
	if stalled["bytesPerSecond"] != int64(0) || stalled["tcpRetransmits"] != nil {
		t.Fatal(stalled)
	}
	final := stats.sample(ctx, start.Add(4*time.Second), 3000, true)
	if final["bytesPerSecond"] != int64(750) || final["sendMs"] != int64(4000) {
		t.Fatal(final)
	}
	if counterValue(nil) != -1 {
		t.Fatal("missing counter shown as zero")
	}
}

func TestTransferSamplerDoesNotBlockBody(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	reader := &progressReader{r: strings.NewReader("synthetic")}
	busy, free := make(chan struct{}), make(chan struct{})
	stats := newSendStats(nil, nil, "device")
	stop := stats.monitor(ctx, reader, func(event map[string]any) {
		select {
		case <-busy:
		default:
			close(busy)
		}
		select {
		case <-free:
		case <-ctx.Done():
		}
	})
	defer stop()
	defer close(free)
	select {
	case <-busy:
	case <-ctx.Done():
		t.Fatal("sampler did not run")
	}
	if _, err := io.Copy(io.Discard, reader); err != nil || reader.bytes.Load() != 9 || ctx.Err() != nil {
		t.Fatal("reader blocked by callback")
	}
}
