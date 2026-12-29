package voxbridge

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/ipn/ipnstate"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
	"tailscale.com/types/views"
)

const testCallID = "123e4567-e89b-42d3-a456-426614174000"

func callJSON(t *testing.T, cmd callRequest) string {
	t.Helper()
	b, err := json.Marshal(cmd)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func TestDesktopRequestAuthModes(t *testing.T) {
	for _, test := range []struct {
		mode, credential string
		valid            bool
	}{
		{"", "Bearer legacy-token", true},
		{"bearer", "Bearer legacy-token", true},
		{"tailnet", "", true},
		{"", "", false},
		{"bearer", "", false},
		{"tailnet", "Bearer legacy-token", false},
		{"tailnet", "\r\nInjected: value", false},
		{"Tailnet", "", false},
		{"unknown", "Bearer legacy-token", false},
	} {
		t.Run(test.mode+"/"+test.credential, func(t *testing.T) {
			chat := baseChatRequest()
			chat.AuthMode, chat.Authorization = test.mode, test.credential
			if _, err := parseChatRequest(chatJSON(t, chat), false); (err == nil) != test.valid {
				t.Fatalf("chat mode validity = %v, wanted %v", err == nil, test.valid)
			}
			call := callRequest{ID: testCallID, PeerID: "n123", Port: callPort, Method: http.MethodGet, Path: "/voxcall/v1/health", AuthMode: test.mode, Authorization: test.credential}
			if _, err := parseCallRequest(callJSON(t, call), false); (err == nil) != test.valid {
				t.Fatalf("call mode validity = %v, wanted %v", err == nil, test.valid)
			}
		})
	}
}

func TestDesktopPrivateTailnetIdentity(t *testing.T) {
	fixture := func() (*ipnstate.Status, *tailcfg.Node) {
		peer := &ipnstate.PeerStatus{ID: "desktop", DNSName: "desktop.private.ts.net.", UserID: 2, InNetworkMap: true}
		status := &ipnstate.Status{CurrentTailnet: &ipnstate.TailnetStatus{MagicDNSSuffix: "private.ts.net"},
			Self: &ipnstate.PeerStatus{ID: "phone", DNSName: "phone.private.ts.net.", UserID: 1},
			Peer: map[key.NodePublic]*ipnstate.PeerStatus{key.NodePublic{}: peer}}
		return status, &tailcfg.Node{StableID: "desktop", Name: peer.DNSName, User: 2}
	}
	status, node := fixture()
	if !desktopSocketIdentity(status, node, "desktop", "tailnet") {
		t.Fatal("private tailnet desktop rejected")
	}
	tags := views.SliceOf([]string{"tag:desktop"})
	status.Peer[key.NodePublic{}].Tags = &tags
	node.Tags = []string{"tag:desktop"}
	if !desktopSocketIdentity(status, node, "desktop", "tailnet") {
		t.Fatal("tagged private tailnet desktop rejected")
	}
	for name, change := range map[string]func(*ipnstate.Status, *tailcfg.Node){
		"wrong socket stable ID": func(s *ipnstate.Status, n *tailcfg.Node) { n.StableID = "other-desktop" },
		"wrong socket name":      func(s *ipnstate.Status, n *tailcfg.Node) { n.Name = "other.private.ts.net." },
		"foreign tailnet": func(s *ipnstate.Status, n *tailcfg.Node) {
			s.Peer[key.NodePublic{}].DNSName = "desktop.foreign.ts.net."
			n.Name = "desktop.foreign.ts.net."
		},
		"suffix lookalike": func(s *ipnstate.Status, n *tailcfg.Node) {
			s.Peer[key.NodePublic{}].DNSName = "desktop.notprivate.ts.net."
			n.Name = "desktop.notprivate.ts.net."
		},
		"nested foreign suffix": func(s *ipnstate.Status, n *tailcfg.Node) {
			s.Peer[key.NodePublic{}].DNSName = "desktop.foreign.private.ts.net."
			n.Name = "desktop.foreign.private.ts.net."
		},
		"no tailnet metadata": func(s *ipnstate.Status, n *tailcfg.Node) { s.CurrentTailnet = nil },
		"no self metadata":    func(s *ipnstate.Status, n *tailcfg.Node) { s.Self = nil },
		"stale peer":          func(s *ipnstate.Status, n *tailcfg.Node) { s.Peer[key.NodePublic{}].InNetworkMap = false },
		"shared netmap peer":  func(s *ipnstate.Status, n *tailcfg.Node) { s.Peer[key.NodePublic{}].AltSharerUserID = 42 },
		"shared socket peer":  func(s *ipnstate.Status, n *tailcfg.Node) { n.Sharer = 42 },
		"jailed socket peer":  func(s *ipnstate.Status, n *tailcfg.Node) { n.IsJailed = true },
	} {
		t.Run(name, func(t *testing.T) {
			status, node := fixture()
			change(status, node)
			if desktopSocketIdentity(status, node, "desktop", "tailnet") {
				t.Fatal("untrusted desktop accepted")
			}
		})
	}
	if desktopSocketIdentity(status, nil, "desktop", "") || desktopSocketIdentity(status, &tailcfg.Node{StableID: "other"}, "desktop", "") {
		t.Fatal("legacy socket identity check was bypassed")
	}
}

func TestCallRequestValidation(t *testing.T) {
	digest := strings.Repeat("a", 64)
	meta, _ := json.Marshal(map[string]any{"size": 3, "audio_sha256": digest})
	base := callRequest{ID: testCallID, PeerID: "n123", Port: callPort, Method: http.MethodPost, Path: "/voxcall/v1/jobs", Authorization: "Bearer secret", Metadata: base64.RawURLEncoding.EncodeToString(meta), Size: 3, SHA256: digest}
	if _, err := parseCallRequest(callJSON(t, base), true); err != nil {
		t.Fatal(err)
	}
	tests := map[string]func(*callRequest){
		"invalid UUID":            func(c *callRequest) { c.ID = "upload-1" },
		"external port":           func(c *callRequest) { c.Port = 80 },
		"path traversal":          func(c *callRequest) { c.Path = "/voxcall/v1/../secret" },
		"query":                   func(c *callRequest) { c.Path = "/voxcall/v1/jobs?url=http://elsewhere" },
		"header injection":        func(c *callRequest) { c.Authorization += "\r\nHost: elsewhere" },
		"missing hash":            func(c *callRequest) { c.SHA256 = "" },
		"metadata mismatch":       func(c *callRequest) { c.Size = 4 },
		"oversize audio":          func(c *callRequest) { c.Size = maxCallAudio + 1 },
		"invalid metadata base64": func(c *callRequest) { c.Metadata += "=" },
		"body with descriptor":    func(c *callRequest) { c.Body = "{}" },
	}
	for name, change := range tests {
		t.Run(name, func(t *testing.T) {
			cmd := base
			change(&cmd)
			if _, err := parseCallRequest(callJSON(t, cmd), true); err == nil {
				t.Fatal("accepted invalid call")
			}
		})
	}
	get := callRequest{ID: testCallID, PeerID: "n123", Port: callPort, Method: http.MethodGet, Path: "/voxcall/v1/jobs/" + digest + "/text", Authorization: "Bearer secret", MaxBytes: maxCallResult}
	if _, err := parseCallRequest(callJSON(t, get), true); err != nil {
		t.Fatal(err)
	}
	get.MaxBytes = maxCallResult + 1
	if _, err := parseCallRequest(callJSON(t, get), true); err == nil {
		t.Fatal("accepted oversize result")
	}
	get.MaxBytes = maxCallResult
	if _, err := parseCallRequest(callJSON(t, get), false); err == nil {
		t.Fatal("accepted result without FD")
	}
	n, _ := testNode(t)
	invalidFD, err := os.Create(t.TempDir() + "/invalid")
	if err != nil {
		t.Fatal(err)
	}
	if raw := n.CallRequest(`{}`, int(invalidFD.Fd())); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("invalid request accepted: " + raw)
	}
	if err := invalidFD.Close(); err == nil {
		t.Fatal("validation failure retained descriptor")
	}
}

// Real private tsnet transport, isolated coordinator, and actual WhoIs check.
func TestCallRequestTwoNodeTransport(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"), AllNodesSameUser: true, MagicDNSDomain: "vox-call-test.ts.net", DNSConfig: &tailcfg.DNSConfig{Proxied: true}, Logf: logger.Discard}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	n, _ := testNode(t)
	receiver := &tsnet.Server{Dir: t.TempDir(), ControlURL: control.HTTPTestServer.URL, Hostname: "vox-call-receiver", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer receiver.Close()
	sender := &tsnet.Server{Dir: n.dir, ControlURL: control.HTTPTestServer.URL, Hostname: "vox-call-sender", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer sender.Close()
	rs, err := receiver.Up(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err = sender.Up(ctx); err != nil {
		t.Fatal(err)
	}
	lc, _ := sender.LocalClient()
	if _, err = lc.Ping(ctx, rs.TailscaleIPs[0], tailcfg.PingTSMP); err != nil {
		t.Fatal(err)
	}
	listener, err := receiver.Listen("tcp", ":8766")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	payload := []byte("synthetic call audio")
	digest := sha256.Sum256(payload)
	hexDigest := hex.EncodeToString(digest[:])
	var posted atomic.Bool
	var tailnetMode atomic.Bool
	started := make(chan struct{}, 1)
	server := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if (tailnetMode.Load() && len(r.Header.Values("Authorization")) != 0) || (!tailnetMode.Load() && r.Header.Get("Authorization") != "Bearer test-token") {
			http.Error(w, "bad credential", 401)
			return
		}
		switch {
		case r.Method == http.MethodPost && r.URL.Path == "/voxcall/v1/jobs":
			data, e := io.ReadAll(io.LimitReader(r.Body, int64(len(payload))+1))
			if e != nil || string(data) != string(payload) || r.ContentLength != int64(len(payload)) {
				http.Error(w, "bad upload", 400)
				return
			}
			posted.Store(true)
			w.WriteHeader(201)
			io.WriteString(w, `{"accepted":true}`)
		case r.Method == http.MethodGet && strings.HasSuffix(r.URL.Path, "/text"):
			w.Header().Set("X-Content-SHA256", hexDigest)
			w.Header().Set("Content-Length", "20")
			w.Write(payload)
		case r.Method == http.MethodGet && r.URL.Path == "/voxcall/v1/health":
			io.WriteString(w, `{"kind":"worker"}`)
		case r.Method == http.MethodGet && r.URL.Path == "/voxcall/v1/jobs/"+strings.Repeat("b", 64):
			w.Header().Set("Location", "http://example.invalid/steal")
			w.WriteHeader(http.StatusTemporaryRedirect)
		case r.Method == http.MethodGet && strings.HasSuffix(r.URL.Path, "/json"):
			started <- struct{}{}
			<-r.Context().Done()
		default:
			http.NotFound(w, r)
		}
	})}
	defer server.Close()
	go server.Serve(listener)
	n.server = sender
	n.started = true
	close(n.ready)
	base := callRequest{ID: testCallID, PeerID: string(rs.Self.ID), Port: callPort, Authorization: "Bearer test-token", TimeoutMs: 30_000}
	bad := base
	bad.PeerID = "different-stable-id"
	bad.Method = http.MethodGet
	bad.Path = "/voxcall/v1/health"
	if raw := n.CallRequest(callJSON(t, bad), -1); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("unselected peer accepted: " + raw)
	}
	metadata, _ := json.Marshal(map[string]any{"size": len(payload), "audio_sha256": hexDigest})
	upload := base
	upload.Method = http.MethodPost
	upload.Path = "/voxcall/v1/jobs"
	upload.Size = int64(len(payload))
	upload.SHA256 = hexDigest
	upload.Metadata = base64.RawURLEncoding.EncodeToString(metadata)
	srcPath := t.TempDir() + "/audio"
	if err := os.WriteFile(srcPath, payload, 0600); err != nil {
		t.Fatal(err)
	}
	src, err := os.Open(srcPath)
	if err != nil {
		t.Fatal(err)
	}
	uploadRaw := n.CallRequest(callJSON(t, upload), int(src.Fd()))
	var uploaded struct {
		OK     bool   `json:"ok"`
		Status int    `json:"status"`
		Bytes  int64  `json:"bytes"`
		SHA256 string `json:"sha256"`
	}
	if err := json.Unmarshal([]byte(uploadRaw), &uploaded); err != nil || !uploaded.OK || uploaded.Status != 201 || uploaded.Bytes != int64(len(payload)) || uploaded.SHA256 != hexDigest {
		t.Fatal("upload result incorrect: " + uploadRaw)
	}
	if err := src.Close(); err == nil {
		t.Fatal("source descriptor remained open")
	}
	if !posted.Load() {
		t.Fatal("server did not receive audio")
	}
	tailnetMode.Store(true)
	base.AuthMode, base.Authorization = "tailnet", ""
	health := base
	health.Method, health.Path = http.MethodGet, "/voxcall/v1/health"
	if raw := n.CallRequest(callJSON(t, health), -1); !strings.Contains(raw, `"ok":true`) || !strings.Contains(raw, `"status":200`) {
		t.Fatal("token-free private tailnet request failed: " + raw)
	}
	get := base
	get.Method = http.MethodGet
	get.Path = "/voxcall/v1/jobs/" + strings.Repeat("a", 64) + "/text"
	get.MaxBytes = maxCallResult
	get.SHA256 = hexDigest
	dstPath := t.TempDir() + "/result"
	dst, err := os.Create(dstPath)
	if err != nil {
		t.Fatal(err)
	}
	getRaw := n.CallRequest(callJSON(t, get), int(dst.Fd()))
	var downloaded struct {
		OK     bool   `json:"ok"`
		Status int    `json:"status"`
		Bytes  int64  `json:"bytes"`
		SHA256 string `json:"sha256"`
	}
	if err := json.Unmarshal([]byte(getRaw), &downloaded); err != nil || !downloaded.OK || downloaded.Status != 200 || downloaded.Bytes != int64(len(payload)) || downloaded.SHA256 != hexDigest {
		t.Fatal("download result incorrect: " + getRaw)
	}
	if err := dst.Close(); err == nil {
		t.Fatal("result descriptor remained open")
	}
	got, err := os.ReadFile(dstPath)
	if err != nil || string(got) != string(payload) {
		t.Fatalf("result mismatch: %v", err)
	}
	get.ID = "123e4567-e89b-42d3-a456-426614174001"
	get.SHA256 = strings.Repeat("b", 64)
	dst2, err := os.Create(t.TempDir() + "/mismatch")
	if err != nil {
		t.Fatal(err)
	}
	if raw := n.CallRequest(callJSON(t, get), int(dst2.Fd())); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("mismatched hash accepted: " + raw)
	}
	if err := dst2.Close(); err == nil {
		t.Fatal("mismatched result descriptor remained open")
	}
	redirect := base
	redirect.ID = "123e4567-e89b-42d3-a456-426614174002"
	redirect.Method = http.MethodGet
	redirect.Path = "/voxcall/v1/jobs/" + strings.Repeat("b", 64)
	// The HTTP client never follows Location, including same-origin redirects.
	if raw := n.CallRequest(callJSON(t, redirect), -1); !strings.Contains(raw, `"status":307`) {
		t.Fatal("redirect was followed: " + raw)
	}
	cancelled := base
	cancelled.ID = "123e4567-e89b-42d3-a456-426614174003"
	cancelled.Method = http.MethodGet
	cancelled.Path = "/voxcall/v1/jobs/" + strings.Repeat("a", 64) + "/json"
	cancelled.MaxBytes = maxCallResult
	cancelDst, err := os.Create(t.TempDir() + "/cancelled")
	if err != nil {
		t.Fatal(err)
	}
	result := make(chan string, 1)
	go func() { result <- n.CallRequest(callJSON(t, cancelled), int(cancelDst.Fd())) }()
	select {
	case <-started:
	case <-ctx.Done():
		t.Fatal("cancel request did not reach worker")
	}
	n.Cancel(cancelled.ID)
	select {
	case raw := <-result:
		if !strings.Contains(raw, `"ok":false`) {
			t.Fatal("canceled call succeeded: " + raw)
		}
	case <-ctx.Done():
		t.Fatal("cancel request did not finish")
	}
	if err := cancelDst.Close(); err == nil {
		t.Fatal("canceled descriptor remained open")
	}
}
