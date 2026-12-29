package voxbridge

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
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

const testChatID = "123e4567-e89b-42d3-a456-426614174001"
const testChatRunID = "123e4567-e89b-42d3-a456-426614174002"

func chatJSON(t *testing.T, cmd chatRequest) string {
	t.Helper()
	data, err := json.Marshal(cmd)
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

func baseChatRequest() chatRequest {
	return chatRequest{ID: testChatID, PeerID: "n123", Port: chatPort, Method: http.MethodGet, Path: chatPrefix + "/health", Authorization: "Bearer test-token"}
}

func uploadChatRequest(t *testing.T, payload []byte) chatRequest {
	t.Helper()
	cmd := baseChatRequest()
	cmd.Method, cmd.Path, cmd.Size = http.MethodPost, chatPrefix+"/uploads", int64(len(payload))
	digest := sha256.Sum256(payload)
	cmd.SHA256 = hex.EncodeToString(digest[:])
	metadata, err := json.Marshal(chatUploadMetadata{ID: testChatID, SessionID: testChatRunID, Name: "fixture.txt", MIME: "text/plain", Size: cmd.Size, SHA256: cmd.SHA256})
	if err != nil {
		t.Fatal(err)
	}
	cmd.Metadata = base64.RawURLEncoding.EncodeToString(metadata)
	return cmd
}

func TestChatRequestValidation(t *testing.T) {
	valid := []struct {
		method, path, body string
		fd                 bool
	}{
		{http.MethodGet, chatPrefix + "/health", "", false},
		{http.MethodGet, chatPrefix + "/models", "", false},
		{http.MethodGet, chatPrefix + "/presets", "", false},
		{http.MethodGet, chatPrefix + "/sessions", "", false},
		{http.MethodPost, chatPrefix + "/sessions", `{"preset_id":"general"}`, false},
		{http.MethodGet, chatPrefix + "/sessions/" + testChatID, "", false},
		{http.MethodPost, chatPrefix + "/runs", `{"input":"hello"}`, false},
		{http.MethodGet, chatPrefix + "/runs/" + testChatRunID, "", false},
		{http.MethodGet, chatPrefix + "/runs/" + testChatRunID + "/events?after=0", "", true},
		{http.MethodGet, chatPrefix + "/runs/" + testChatRunID + "/events?after=9223372036854775807", "", true},
		{http.MethodPost, chatPrefix + "/runs/" + testChatRunID + "/stop", `{}`, false},
	}
	for _, entry := range valid {
		cmd := baseChatRequest()
		cmd.Method, cmd.Path, cmd.Body = entry.method, entry.path, entry.body
		parsed, err := parseChatRequest(chatJSON(t, cmd), entry.fd)
		if err != nil {
			t.Fatalf("valid %s %s rejected: %v", entry.method, entry.path, err)
		}
		wantTimeout := int64(60_000)
		if entry.fd {
			wantTimeout = 20 * 60 * 1000
		}
		if parsed.TimeoutMs != wantTimeout {
			t.Fatalf("incorrect timeout %d for %s", parsed.TimeoutMs, entry.path)
		}
	}
	upload := uploadChatRequest(t, []byte("abc"))
	if cmd, err := parseChatRequest(chatJSON(t, upload), true); err != nil || cmd.TimeoutMs != 120_000 {
		t.Fatalf("valid upload rejected: %v", err)
	}
	for name, change := range map[string]func(*chatRequest){
		"external port":        func(c *chatRequest) { c.Port = 80 },
		"bad request ID":       func(c *chatRequest) { c.ID = "request" },
		"uppercase UUID":       func(c *chatRequest) { c.ID = strings.ToUpper(c.ID) },
		"bad peer":             func(c *chatRequest) { c.PeerID = "n123\n" },
		"header injection":     func(c *chatRequest) { c.Authorization += "\r\nHost: other" },
		"external URL":         func(c *chatRequest) { c.Path = "https://example.invalid/" },
		"traversal":            func(c *chatRequest) { c.Path = chatPrefix + "/../health" },
		"encoded path":         func(c *chatRequest) { c.Path = chatPrefix + "/%68ealth" },
		"GET body":             func(c *chatRequest) { c.Body = "{}" },
		"upload fields":        func(c *chatRequest) { c.Size = 1 },
		"negative timeout":     func(c *chatRequest) { c.TimeoutMs = -1 },
		"excess timeout":       func(c *chatRequest) { c.TimeoutMs = 20*60*1000 + 1 },
		"query on metadata":    func(c *chatRequest) { c.Path += "?after=0" },
		"unsupported DELETE":   func(c *chatRequest) { c.Method = http.MethodDelete },
		"unsupported endpoint": func(c *chatRequest) { c.Path = chatPrefix + "/config" },
	} {
		t.Run(name, func(t *testing.T) {
			cmd := baseChatRequest()
			change(&cmd)
			if _, err := parseChatRequest(chatJSON(t, cmd), false); err == nil {
				t.Fatal("invalid chat request accepted")
			}
		})
	}
	for _, suffix := range []string{"?after=-1", "?after=01", "?after=+1", "?after=", "?after=1&after=2", "?after=9223372036854775808", "?after=1;url=x", "?other=1"} {
		cmd := baseChatRequest()
		cmd.Path = chatPrefix + "/runs/" + testChatRunID + "/events" + suffix
		if _, err := parseChatRequest(chatJSON(t, cmd), true); err == nil {
			t.Fatalf("bad SSE cursor accepted: %s", suffix)
		}
	}
	for _, bad := range []string{`{"id":"x","extra":1}`, `{} {}`, strings.Repeat(" ", maxChatRequestMetadata+1)} {
		if _, err := parseChatRequest(bad, false); err == nil {
			t.Fatal("invalid JSON metadata accepted")
		}
	}
	for _, body := range []string{"null", "[]", "{} {}", strings.Repeat(" ", maxChatBody+1)} {
		cmd := baseChatRequest()
		cmd.Method, cmd.Path, cmd.Body = http.MethodPost, chatPrefix+"/runs", body
		if _, err := parseChatRequest(chatJSON(t, cmd), false); err == nil {
			t.Fatal("invalid JSON body accepted")
		}
	}
	for name, change := range map[string]func(*chatRequest){
		"wrong size":      func(c *chatRequest) { c.Size++ },
		"oversize":        func(c *chatRequest) { c.Size = maxChatUpload + 1 },
		"zero size":       func(c *chatRequest) { c.Size = 0 },
		"wrong hash":      func(c *chatRequest) { c.SHA256 = strings.Repeat("b", 64) },
		"missing hash":    func(c *chatRequest) { c.SHA256 = "" },
		"padded metadata": func(c *chatRequest) { c.Metadata += "=" },
		"JSON with FD":    func(c *chatRequest) { c.Body = "{}" },
	} {
		t.Run(name, func(t *testing.T) {
			cmd := upload
			change(&cmd)
			if _, err := parseChatRequest(chatJSON(t, cmd), true); err == nil {
				t.Fatal("invalid upload accepted")
			}
		})
	}
	if _, err := parseChatRequest(chatJSON(t, upload), false); err == nil {
		t.Fatal("upload without descriptor accepted")
	}
	if _, err := parseChatRequest(chatJSON(t, baseChatRequest()), true); err == nil {
		t.Fatal("metadata with descriptor accepted")
	}
}

func chatHTTP(t *testing.T, server *httptest.Server, cmd chatRequest, file *os.File) string {
	t.Helper()
	address := strings.TrimPrefix(server.URL, "http://")
	conn, err := net.DialTimeout("tcp", address, time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return performChatHTTP(ctx, conn, address, cmd, file)
}

func TestChatHTTPFragmentedStreamWaitsForEOF(t *testing.T) {
	payload := "id: 1\nevent: snapshot\ndata: {\"text\":\"snow 雪\",\"status\":\"completed\"}\n\n"
	flushed := make(chan struct{})
	release := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer test-token" || r.Header.Get("Accept") != "text/event-stream" {
			t.Error("missing stream headers")
		}
		w.Header().Set("Content-Type", "text/event-stream; charset=utf-8")
		for _, b := range []byte(payload) {
			w.Write([]byte{b})
			w.(http.Flusher).Flush()
		}
		close(flushed)
		<-release
		io.WriteString(w, ": final keepalive\n\n")
	}))
	defer server.Close()
	file, err := os.CreateTemp(t.TempDir(), "events")
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	cmd := baseChatRequest()
	cmd.Path = chatPrefix + "/runs/" + testChatRunID + "/events?after=0"
	result := make(chan string, 1)
	go func() { result <- chatHTTP(t, server, cmd, file) }()
	select {
	case <-flushed:
	case <-time.After(5 * time.Second):
		close(release)
		t.Fatal("stream did not start")
	}
	select {
	case raw := <-result:
		close(release)
		t.Fatal("stream finished before socket EOF: " + raw)
	case <-time.After(30 * time.Millisecond):
	}
	close(release)
	raw := <-result
	if !strings.Contains(raw, `"ok":true`) || !strings.Contains(raw, `"body":""`) {
		t.Fatal("stream failed: " + raw)
	}
	data, err := os.ReadFile(file.Name())
	if err != nil || string(data) != payload+": final keepalive\n\n" {
		t.Fatalf("fragmented bytes changed: %q %v", data, err)
	}
}

func TestChatHTTPLimitsAndRedirects(t *testing.T) {
	var redirected atomic.Bool
	destination := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { redirected.Store(true) }))
	defer destination.Close()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case chatPrefix + "/health":
			w.Header().Set("Location", destination.URL)
			w.WriteHeader(http.StatusTemporaryRedirect)
		case chatPrefix + "/models":
			io.WriteString(w, strings.Repeat("x", maxChatReply+1))
		case chatPrefix + "/runs/" + testChatRunID + "/events":
			w.Header().Set("Content-Type", "text/event-stream")
			io.CopyN(w, zeroChatReader{}, maxChatStream+1)
		default:
			w.Header().Set("Content-Type", "application/json")
			io.WriteString(w, `{}`)
		}
	}))
	defer server.Close()
	cmd := baseChatRequest()
	if raw := chatHTTP(t, server, cmd, nil); !strings.Contains(raw, `"status":307`) || redirected.Load() {
		t.Fatal("redirect was followed or hidden: " + raw)
	}
	cmd.Path = chatPrefix + "/models"
	if raw := chatHTTP(t, server, cmd, nil); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("oversize JSON accepted: " + raw)
	}
	file, err := os.CreateTemp(t.TempDir(), "limit")
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	cmd.Path = chatPrefix + "/runs/" + testChatRunID + "/events"
	if raw := chatHTTP(t, server, cmd, file); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("oversize stream accepted: " + raw)
	}
	if info, err := file.Stat(); err != nil || info.Size() > maxChatStream {
		t.Fatalf("stream wrote beyond limit: %v %v", info, err)
	}
}

type zeroChatReader struct{}

func (zeroChatReader) Read(p []byte) (int, error) {
	clear(p)
	return len(p), nil
}

func TestChatRequestDescriptorAndCancelIsolation(t *testing.T) {
	n, _ := testNode(t)
	invalid, err := os.CreateTemp(t.TempDir(), "invalid")
	if err != nil {
		t.Fatal(err)
	}
	if raw := n.ChatRequest(`{}`, int(invalid.Fd())); !strings.Contains(raw, `"ok":false`) {
		t.Fatal("invalid request accepted")
	}
	if err := invalid.Close(); err == nil {
		t.Fatal("validation failure retained descriptor")
	}
	for _, closeNode := range []bool{false, true} {
		t.Run(map[bool]string{false: "cancel", true: "close"}[closeNode], func(t *testing.T) {
			n, _ := testNode(t)
			cmd := baseChatRequest()
			cmd.Path = chatPrefix + "/runs/" + testChatRunID + "/events?after=0"
			file, err := os.CreateTemp(t.TempDir(), "cancel")
			if err != nil {
				t.Fatal(err)
			}
			var unrelated atomic.Bool
			n.cancelMu.Lock()
			n.transfers["other-transfer"] = func() { unrelated.Store(true) }
			n.cancelMu.Unlock()
			result := make(chan string, 1)
			go func() { result <- n.ChatRequest(chatJSON(t, cmd), int(file.Fd())) }()
			deadline := time.Now().Add(2 * time.Second)
			for {
				n.cancelMu.Lock()
				active := n.chatRequests[cmd.ID] != nil
				n.cancelMu.Unlock()
				if active {
					break
				}
				if time.Now().After(deadline) {
					t.Fatal("chat request was not registered")
				}
				time.Sleep(time.Millisecond)
			}
			if closeNode {
				n.Close()
			} else {
				n.Cancel(cmd.ID)
				if unrelated.Load() {
					t.Fatal("chat cancel affected unrelated transfer")
				}
			}
			select {
			case raw := <-result:
				if !strings.Contains(raw, `"ok":false`) {
					t.Fatal("cancelled operation succeeded: " + raw)
				}
			case <-time.After(2 * time.Second):
				t.Fatal("cancellation did not finish")
			}
			if err := file.Close(); err == nil {
				t.Fatal("cancellation retained descriptor")
			}
		})
	}
}

func TestChatRequestTwoNodeTransport(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"), AllNodesSameUser: true, MagicDNSDomain: "vox-chat-test.ts.net", DNSConfig: &tailcfg.DNSConfig{Proxied: true}, Logf: logger.Discard}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	n, _ := testNode(t)
	receiver := &tsnet.Server{Dir: t.TempDir(), ControlURL: control.HTTPTestServer.URL, Hostname: "vox-chat-receiver", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
	defer receiver.Close()
	sender := &tsnet.Server{Dir: n.dir, ControlURL: control.HTTPTestServer.URL, Hostname: "vox-chat-sender", Ephemeral: true, Store: new(mem.Store), UserLogf: logger.Discard, Logf: logger.Discard}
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
	listener, err := receiver.Listen("tcp", ":8767")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	var requests atomic.Int32
	var tailnetMode atomic.Bool
	server := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		if (tailnetMode.Load() && len(r.Header.Values("Authorization")) != 0) || (!tailnetMode.Load() && r.Header.Get("Authorization") != "Bearer test-token") {
			http.Error(w, "bad credential", 401)
			return
		}
		if r.URL.Path == chatPrefix+"/uploads" {
			data, err := io.ReadAll(r.Body)
			if err != nil || string(data) != "synthetic document" || r.Header.Get("X-Vox-Metadata") == "" {
				http.Error(w, "bad upload", 400)
				return
			}
			w.WriteHeader(http.StatusCreated)
		}
		io.WriteString(w, `{"kind":"vox-chat"}`)
	})}
	defer server.Close()
	go server.Serve(listener)
	n.server, n.started = sender, true
	close(n.ready)
	cmd := baseChatRequest()
	cmd.PeerID = "unselected-stable-id"
	if raw := n.ChatRequest(chatJSON(t, cmd), -1); !strings.Contains(raw, `"ok":false`) || requests.Load() != 0 {
		t.Fatal("unselected peer received request: " + raw)
	}
	cmd.PeerID = string(rs.Self.ID)
	if raw := n.ChatRequest(chatJSON(t, cmd), -1); !strings.Contains(raw, `"ok":true`) || !strings.Contains(raw, `"status":200`) {
		t.Fatal("authenticated request failed: " + raw)
	}
	tailnetMode.Store(true)
	cmd.AuthMode, cmd.Authorization = "tailnet", ""
	if raw := n.ChatRequest(chatJSON(t, cmd), -1); !strings.Contains(raw, `"ok":true`) || !strings.Contains(raw, `"status":200`) {
		t.Fatal("token-free private tailnet request failed: " + raw)
	}
	cmd = uploadChatRequest(t, []byte("synthetic document"))
	cmd.PeerID = string(rs.Self.ID)
	cmd.AuthMode, cmd.Authorization = "tailnet", ""
	file, err := os.CreateTemp(t.TempDir(), "upload")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = file.WriteString("synthetic document"); err != nil {
		t.Fatal(err)
	}
	if _, err = file.Seek(0, io.SeekStart); err != nil {
		t.Fatal(err)
	}
	raw := n.ChatRequest(chatJSON(t, cmd), int(file.Fd()))
	if !strings.Contains(raw, `"ok":true`) || !strings.Contains(raw, `"status":201`) || !strings.Contains(raw, `"bytes":18`) {
		t.Fatal("authenticated upload failed: " + raw)
	}
	if err := file.Close(); err == nil {
		t.Fatal("upload retained descriptor")
	}
}
