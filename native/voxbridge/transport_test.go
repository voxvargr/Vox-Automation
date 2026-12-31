package voxbridge

import (
	"bytes"
	"context"
	"crypto/sha256"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/feature/taildrop"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

// This uses real userspace WireGuard/tsnet and upstream Taildrop against an
// isolated upstream test coordinator+DERP, never the user's tailnet or credentials.
func TestEmbeddedTsnetAcknowledgementAndTaildropGate(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"), AllNodesSameUser: true, MagicDNSDomain: "vox-test.ts.net", DNSConfig: &tailcfg.DNSConfig{Proxied: true}, Logf: logger.Discard}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	n, _ := testNode(t)
	receiver := &tsnet.Server{Dir: n.dir, ControlURL: control.HTTPTestServer.URL, Hostname: "vox-fixture-receiver", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer receiver.Close()
	sender := &tsnet.Server{Dir: t.TempDir(), ControlURL: control.HTTPTestServer.URL, Hostname: "vox-fixture-sender", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer sender.Close()
	rs, e := receiver.Up(ctx)
	if e != nil {
		t.Fatal(e)
	}
	ss, e := sender.Up(ctx)
	if e != nil {
		t.Fatal(e)
	}
	lc, e := sender.LocalClient()
	if e != nil {
		t.Fatal(e)
	}
	if _, e = lc.Ping(ctx, rs.TailscaleIPs[0], tailcfg.PingTSMP); e != nil {
		t.Fatal(e)
	}
	listener, e := receiver.Listen("tcp", ":8765")
	if e != nil {
		t.Fatal(e)
	}
	defer listener.Close()
	receiverLC, _ := receiver.LocalClient()
	server := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		who, e := receiverLC.WhoIs(r.Context(), r.RemoteAddr)
		if e != nil || who.Node == nil || who.Node.StableID != ss.Self.ID {
			http.Error(w, "wrong peer", 401)
			return
		}
		io.WriteString(w, `{"durable":true}`)
	})}
	defer server.Close()
	go server.Serve(listener)
	n.server = sender
	n.started = true
	close(n.ready)
	raw := n.request(ctx, sender, command{Op: "probe", PeerID: string(rs.Self.ID), Path: "/test"})
	if !strings.Contains(raw, `"status":200`) || !strings.Contains(raw, `durable`) {
		t.Fatal("real tsnet ACK failed: " + raw)
	}
	taildrop.SetVoxReceiveHooks(&taildrop.VoxReceiveHooks{Begin: n.beginIncoming, Progress: n.incomingProgress, Complete: n.completeIncoming, Failed: n.failIncoming, CheckQuota: n.checkIncomingQuota})
	defer taildrop.SetVoxReceiveHooks(nil)
	fixture := bytes.Repeat([]byte("synthetic-taildrop-fixture\n"), 4096)
	if e = lc.PushFile(ctx, rs.Self.ID, int64(len(fixture)), "fixture.txt", bytes.NewReader(fixture)); e == nil {
		t.Fatal("default-Off receiving accepted a real Taildrop upload")
	}
	n.receiptMu.Lock()
	count := len(n.receipts)
	n.receiptMu.Unlock()
	if count != 0 {
		t.Fatal("Off upload created a receipt")
	}
	if e = n.setReceivingOn(ctx, receiver, true); e != nil {
		t.Fatal(e)
	}
	if e = lc.PushFile(ctx, rs.Self.ID, int64(len(fixture)), "fixture.txt", bytes.NewReader(fixture)); e != nil {
		t.Fatal(e)
	}
	restore, err := n.beginSendMode(sender, true)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := n.beginSendMode(sender, false); err == nil {
		t.Fatal("trial overlapped standard upload")
	}
	err = lc.PushFile(ctx, rs.Self.ID, int64(len(fixture)), "rack-fixture.txt", bytes.NewReader(fixture))
	restore()
	if err != nil {
		t.Fatal(err)
	}
	standard, err := n.beginSendMode(sender, false)
	if err != nil {
		t.Fatal(err)
	}
	standard()
	if counterValue(tcpRetransmits(sender)) < 0 {
		t.Fatal("embedded TCP retransmit counter unavailable")
	}
	n.receiptMu.Lock()
	var r *receipt
	for _, item := range n.receipts {
		if item.State == "received" {
			copy := *item
			r = &copy
		}
	}
	n.receiptMu.Unlock()
	if r == nil {
		t.Fatal("no durable native receipt")
	}
	saved, e := os.ReadFile(n.inboxDir() + string(os.PathSeparator) + r.SpoolName)
	if e != nil {
		t.Fatal(e)
	}
	if sha256.Sum256(saved) != sha256.Sum256(fixture) {
		t.Fatal("Taildrop checksum mismatch")
	}
	// Stream 128 MiB without constructing a 128 MiB byte slice. Hold the source
	// after 4 MiB so the independent notification socket must work mid-transfer.
	var streamed atomic.Int64
	taildrop.SetVoxReceiveHooks(&taildrop.VoxReceiveHooks{Begin: n.beginIncoming, Progress: func(id string, b int64) { streamed.Store(b); n.incomingProgress(id, b) }, Complete: n.completeIncoming, Failed: n.failIncoming, CheckQuota: n.checkIncomingQuota})
	release := make(chan struct{})
	releaseClosed := false
	defer func() {
		if !releaseClosed {
			close(release)
		}
	}()
	streamCtx, cancelStream := context.WithCancel(ctx)
	defer cancelStream()
	pattern := &boundedPatternReader{ctx: streamCtx, remaining: 128 << 20, release: release}
	sourceHash := sha256.New()
	runtime.GC()
	var baseline runtime.MemStats
	runtime.ReadMemStats(&baseline)
	var peak atomic.Uint64
	peak.Store(baseline.HeapAlloc)
	sampleCtx, stopSample := context.WithCancel(ctx)
	defer stopSample()
	go func() {
		ticker := time.NewTicker(10 * time.Millisecond)
		defer ticker.Stop()
		for {
			select {
			case <-sampleCtx.Done():
				return
			case <-ticker.C:
				var m runtime.MemStats
				runtime.ReadMemStats(&m)
				for old := peak.Load(); m.HeapAlloc > old; old = peak.Load() {
					if peak.CompareAndSwap(old, m.HeapAlloc) {
						break
					}
				}
			}
		}
	}()
	transferDone := make(chan error, 1)
	go func() {
		transferDone <- lc.PushFile(streamCtx, rs.Self.ID, 128<<20, "large-fixture.bin", io.TeeReader(pattern, sourceHash))
	}()
	for streamed.Load() < 4<<20 {
		select {
		case err := <-transferDone:
			t.Fatalf("large transfer stopped before concurrent request: %v", err)
		case <-ctx.Done():
			t.Fatal(ctx.Err())
		case <-time.After(5 * time.Millisecond):
		}
	}
	requestCtx, stopRequest := context.WithTimeout(ctx, 5*time.Second)
	start := time.Now()
	response := n.request(requestCtx, sender, command{Op: "probe", PeerID: string(rs.Self.ID), Path: "/during-large-taildrop"})
	stopRequest()
	if !strings.Contains(response, `"status":200`) {
		t.Fatal("notification request stalled during active Taildrop: " + response)
	}
	latency := time.Since(start)
	n.receiptMu.Lock()
	interruptedID := ""
	for id, item := range n.receipts {
		if item.Name == "large-fixture.bin" && item.State == "receiving" {
			interruptedID = id
		}
	}
	n.receiptMu.Unlock()
	if interruptedID == "" {
		t.Fatal("missing active receive generation")
	}
	if e = n.setReceivingOn(ctx, receiver, false); e != nil {
		t.Fatal(e)
	}
	cancelStream()
	close(release)
	releaseClosed = true
	select {
	case err := <-transferDone:
		if err == nil {
			t.Fatal("disabled incomplete stream falsely succeeded")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("disabled incoming transfer did not stop")
	}
	for deadline := time.Now().Add(5 * time.Second); ; {
		n.receiptMu.Lock()
		state := n.receipts[interruptedID].State
		n.receiptMu.Unlock()
		if state == "interrupted" {
			break
		}
		if state == "received" || time.Now().After(deadline) {
			t.Fatalf("disabled partial state: %s", state)
		}
		time.Sleep(5 * time.Millisecond)
	}
	if response = n.request(ctx, sender, command{Op: "probe", PeerID: string(rs.Self.ID), Path: "/while-taildrop-off"}); !strings.Contains(response, `"status":200`) {
		t.Fatal("file Off interrupted notification transport")
	}
	if e = n.setReceivingOn(ctx, receiver, true); e != nil {
		t.Fatal(e)
	}
	sourceHash = sha256.New()
	resumedPattern := &boundedPatternReader{ctx: ctx, remaining: 128 << 20, release: release}
	if e = lc.PushFile(ctx, rs.Self.ID, 128<<20, "large-fixture.bin", io.TeeReader(resumedPattern, sourceHash)); e != nil {
		t.Fatal(e)
	}
	n.receiptMu.Lock()
	resumedState := n.receipts[interruptedID].State
	n.receiptMu.Unlock()
	if resumedState != "received" {
		t.Fatal("upstream resume did not retain durable generation")
	}
	if err := ctx.Err(); err != nil {
		t.Fatal(err)
	}
	stopSample()
	n.receiptMu.Lock()
	var large *receipt
	for _, item := range n.receipts {
		if item.Name == "large-fixture.bin" && item.State == "received" {
			copy := *item
			large = &copy
		}
	}
	n.receiptMu.Unlock()
	if large == nil {
		t.Fatal("large stream not durably received")
	}
	largeFile, e := os.Open(n.inboxDir() + string(os.PathSeparator) + large.SpoolName)
	if e != nil {
		t.Fatal(e)
	}
	receivedHash := sha256.New()
	receivedBytes, e := io.CopyBuffer(receivedHash, largeFile, make([]byte, 64<<10))
	largeFile.Close()
	if e != nil || receivedBytes != 128<<20 || !bytes.Equal(sourceHash.Sum(nil), receivedHash.Sum(nil)) {
		t.Fatal("large streamed checksum/length mismatch")
	}
	heapGrowth := uint64(0)
	if peak.Load() > baseline.HeapAlloc {
		heapGrowth = peak.Load() - baseline.HeapAlloc
	}
	if heapGrowth > 96<<20 {
		t.Fatalf("stream heap growth exceeded bounded-buffer budget: %d bytes", heapGrowth)
	}
	t.Logf("128 MiB streamed checksum and real mid-transfer Off/cancel/resume generation passed; concurrent private HTTP ACK latency %v; sampled Go heap growth %d bytes", latency, heapGrowth)
	if e = n.setReceivingOn(ctx, receiver, false); e != nil {
		t.Fatal(e)
	}
	if e = lc.PushFile(ctx, rs.Self.ID, 1, "blocked.txt", bytes.NewReader([]byte("x"))); e == nil {
		t.Fatal("Off toggle accepted a real upload")
	}
	t.Log("Real tsnet private HTTP identity/ACK and upstream Taildrop Off/On/Off checksum transfer passed on host; no Android or stock-client interoperability claim")
}

type boundedPatternReader struct {
	ctx               context.Context
	remaining, offset int64
	release           <-chan struct{}
}

func (r *boundedPatternReader) Read(p []byte) (int, error) {
	if r.remaining == 0 {
		return 0, io.EOF
	}
	if r.offset >= 4<<20 {
		select {
		case <-r.release:
		case <-r.ctx.Done():
			return 0, r.ctx.Err()
		}
	}
	count := len(p)
	if int64(count) > r.remaining {
		count = int(r.remaining)
	}
	for i := 0; i < count; i++ {
		p[i] = byte((r.offset + int64(i)) % 251)
	}
	r.offset += int64(count)
	r.remaining -= int64(count)
	return count, nil
}
