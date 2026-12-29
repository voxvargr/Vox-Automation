package voxbridge

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

type pairingCallback func(string, string) (string, error)

func (f pairingCallback) OnEvent(kind, payload string) (string, error) {
	return f(kind, payload)
}

func TestNotificationPeerNameIsBoundedAndSafe(t *testing.T) {
	if got := notificationPeerName(" \tvox-\u202ereceiver\n.ts.net. "); got != "vox-receiver.ts.net" {
		t.Fatalf("unsafe peer label: %q", got)
	}
	if got := notificationPeerName("vox-phone.ts.net."); got != "vox-phone.ts.net" {
		t.Fatal(got)
	}
	if got := notificationPeerName(strings.Repeat("\u2603", 200)); len([]rune(got)) != 128 {
		t.Fatalf("unbounded peer name: %d", len([]rune(got)))
	}
}

// Uses a private upstream test coordinator and actual userspace WireGuard sockets.
// A request cannot replace the identity/name supplied to Android by WhoIs.
func TestPairingRequestUsesAuthenticatedPeerMetadata(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"), AllNodesSameUser: true, MagicDNSDomain: "vox-test.ts.net", DNSConfig: &tailcfg.DNSConfig{Proxied: true}, Logf: logger.Discard}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	clientNode, _ := testNode(t)
	serverNode, _ := testNode(t)
	server := &tsnet.Server{Dir: serverNode.dir, ControlURL: control.HTTPTestServer.URL, Hostname: "vox-pair-receiver", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer server.Close()
	client := &tsnet.Server{Dir: clientNode.dir, ControlURL: control.HTTPTestServer.URL, Hostname: "vox-pair-requester", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer client.Close()
	serverStatus, err := server.Up(ctx)
	if err != nil {
		t.Fatal(err)
	}
	clientStatus, err := client.Up(ctx)
	if err != nil {
		t.Fatal(err)
	}
	lc, err := client.LocalClient()
	if err != nil {
		t.Fatal(err)
	}
	if _, err = lc.Ping(ctx, serverStatus.TailscaleIPs[0], tailcfg.PingTSMP); err != nil {
		t.Fatal(err)
	}
	listener, err := server.Listen("tcp", ":8765")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	received := make(chan map[string]any, 4)
	serverNode.server = server
	serverNode.listenWanted = true
	serverNode.cb = pairingCallback(func(kind, payload string) (string, error) {
		var request map[string]any
		if err := json.Unmarshal([]byte(payload), &request); err != nil {
			return "", err
		}
		received <- request
		return `{"status":202,"body":{"state":"waiting"}}`, nil
	})
	httpServer := &http.Server{Handler: http.HandlerFunc(serverNode.serveRequest)}
	defer httpServer.Close()
	go httpServer.Serve(listener)
	clientNode.server = client
	clientNode.started = true
	close(clientNode.ready)
	body := `{"peerID":"forged-node","peerName":"forged-name"}`
	raw := clientNode.request(ctx, client, command{Op: "request", PeerID: string(serverStatus.Self.ID), Path: "/vox/v1/pair", Body: json.RawMessage(body), Authorization: "fixture-credential"})
	if !strings.Contains(raw, `"status":202`) || !strings.Contains(raw, `waiting`) {
		t.Fatal("pairing request failed: " + raw)
	}
	select {
	case request := <-received:
		if request["peerID"] != string(clientStatus.Self.ID) {
			t.Fatalf("request body replaced authenticated identity: %v", request["peerID"])
		}
		if name, ok := request["peerName"].(string); !ok || !strings.Contains(name, "vox-pair-requester") || strings.Contains(name, "forged") {
			t.Fatalf("request body replaced authenticated name: %v", request["peerName"])
		}
		if request["body"] != body || request["authorization"] != "fixture-credential" || request["method"] != http.MethodPost {
			t.Fatal("pairing request metadata was not preserved")
		}
	case <-ctx.Done():
		t.Fatal(ctx.Err())
	}
	// Unknown StableIDs fail locally; no request may be delivered to a guessed peer.
	if raw = clientNode.request(ctx, client, command{Op: "request", PeerID: "forged-node", Path: "/vox/v1/pair", Body: json.RawMessage(body)}); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("unknown selected identity accepted: " + raw)
	}
	if len(received) != 0 {
		t.Fatal("unknown identity delivered a request")
	}
}
