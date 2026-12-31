// Package voxbridge binds the private userspace Tailscale node to Android.
// Only metadata and small notification messages cross gomobile; files use owned FDs.
package voxbridge

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"

	_ "golang.org/x/mobile/bind"

	"tailscale.com/feature"
	"tailscale.com/feature/taildrop"
	"tailscale.com/ipn"
	"tailscale.com/logtail"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

const notificationPort = "8765"
const maxNotificationBytes = 64 << 10
const receiptKey = "vox.receipts.v1"

// State must return nil only for a genuinely absent key. Errors fail closed.
type State interface {
	Read(key string) ([]byte, error)
	Write(key string, value []byte) error
}

// Callback is invoked on a Go worker, never the Android main thread.
// incoming and request callbacks must return their durable result synchronously.
type Callback interface {
	OnEvent(kind, payload string) (string, error)
}
type stateStore struct {
	state State
	mu    sync.Mutex
}

func (s *stateStore) ReadState(k ipn.StateKey) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	b, e := s.state.Read(string(k))
	if e != nil {
		return nil, e
	}
	if b == nil {
		return nil, ipn.ErrStateNotExist
	}
	return append([]byte(nil), b...), nil
}
func (s *stateStore) WriteState(k ipn.StateKey, b []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.state.Write(string(k), b)
}

type Node struct {
	sendMode         sync.RWMutex
	mu               sync.Mutex
	dir, name        string
	state            State
	cb               Callback
	server           *tsnet.Server
	ready            chan struct{}
	startErr         error
	started, closed  bool
	ctx              context.Context
	stop             context.CancelFunc
	listener         net.Listener
	listenGeneration uint64
	listenWanted     bool
	listenOpening    bool
	cancelMu         sync.Mutex
	transfers        map[string]context.CancelFunc
	callRequests     map[string]context.CancelFunc
	chatRequests     map[string]context.CancelFunc
	requestMu        sync.Mutex
	requests         map[string]context.CancelFunc
	receiptMu        sync.Mutex
	receipts         map[string]*receipt
	lastProgress     sync.Map
}
type receipt struct {
	ID         string `json:"id"`
	PeerID     string `json:"peerID"`
	Name       string `json:"name"`
	Size       int64  `json:"size"`
	SpoolName  string `json:"spoolName"`
	State      string `json:"state"`
	SourcePath string `json:"sourcePath,omitempty"`
	At         int64  `json:"at"`
}
type interfaceSnapshot struct {
	Name      string   `json:"name"`
	Index     int      `json:"index"`
	MTU       int      `json:"mtu"`
	Flags     int      `json:"flags"`
	Addresses []string `json:"addresses"`
}

var interfaceData atomic.Pointer[[]netmon.Interface]
var registerInterfaces sync.Once
var silenceStandardLog sync.Once

func NewNode(dir, hostname string, state State, cb Callback) *Node {
	silenceStandardLog.Do(func() { log.SetOutput(io.Discard) })
	ctx, cancel := context.WithCancel(context.Background())
	return &Node{dir: dir, name: hostname, state: state, cb: cb, ready: make(chan struct{}), ctx: ctx, stop: cancel, transfers: make(map[string]context.CancelFunc), callRequests: make(map[string]context.CancelFunc), chatRequests: make(map[string]context.CancelFunc), requests: make(map[string]context.CancelFunc), receipts: make(map[string]*receipt)}
}
func encode(v any) string    { b, _ := json.Marshal(v); return string(b) }
func failure(e error) string { return encode(map[string]any{"ok": false, "error": safeError(e)}) }
func safeError(e error) string {
	if e == nil {
		return ""
	}
	s := e.Error()
	if strings.Contains(s, "context canceled") {
		return "canceled"
	}
	if strings.Contains(s, "deadline exceeded") {
		return "timeout"
	}
	return "transport: " + errorCategory(e)
}
func errorCategory(e error) string {
	if e == nil {
		return ""
	}
	switch {
	case errors.Is(e, context.Canceled):
		return "canceled"
	case errors.Is(e, context.DeadlineExceeded):
		return "timeout"
	case errors.Is(e, os.ErrPermission):
		return "permission"
	case errors.Is(e, os.ErrNotExist):
		return "not_found"
	}
	var ne net.Error
	if errors.As(e, &ne) {
		return "network"
	}
	return "unavailable"
}
func (n *Node) emit(kind string, v any) (string, error) {
	if n.cb == nil {
		return "", errors.New("missing Android callback")
	}
	return n.cb.OnEvent(kind, encode(v))
}
func requireACK(raw string, e error) error {
	if e != nil {
		return e
	}
	var ack struct {
		OK bool `json:"ok"`
	}
	if json.Unmarshal([]byte(raw), &ack) != nil || !ack.OK {
		return errors.New("durable receipt was not acknowledged")
	}
	return nil
}

func (n *Node) Start() string {
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return failure(errors.New("closed"))
	}
	if n.started {
		n.mu.Unlock()
		return `{"ok":true}`
	}
	n.started = true
	n.mu.Unlock()
	registerInterfaces.Do(func() {
		netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
			if p := interfaceData.Load(); p != nil {
				return *p, nil
			}
			return nil, nil
		})
	})
	logtail.Disable()
	if !feature.IsRegistered("taildrop") {
		n.mu.Lock()
		n.startErr = errors.New("Taildrop feature not registered")
		close(n.ready)
		n.mu.Unlock()
		return failure(n.startErr)
	}
	go n.run()
	return `{"ok":true}`
}
func (n *Node) run() {
	err := os.MkdirAll(n.dir, 0700)
	if err == nil {
		err = preparePlatformStorage(n.dir)
	}
	if err == nil {
		err = n.loadReceipts()
	}
	if err == nil {
		err = os.MkdirAll(n.inboxDir(), 0700)
	}
	s := &tsnet.Server{Dir: n.dir, Hostname: n.name, Store: &stateStore{state: n.state}, Ephemeral: false, Logf: func(string, ...any) {}, UserLogf: func(string, ...any) {}}
	n.mu.Lock()
	n.server = s
	n.mu.Unlock()
	taildrop.SetVoxReceiveHooks(&taildrop.VoxReceiveHooks{Begin: n.beginIncoming, Progress: n.incomingProgress, Complete: n.completeIncoming, Failed: n.failIncoming, CheckQuota: n.checkIncomingQuota})
	if err == nil {
		err = s.Start()
	}
	n.mu.Lock()
	n.startErr = err
	closed := n.closed
	close(n.ready)
	n.mu.Unlock()
	if err != nil {
		n.emit("status", map[string]any{"state": "Error", "connected": false, "errorCategory": errorCategory(err)})
		return
	}
	if closed {
		s.Close()
		return
	}
	lc, err := s.LocalClient()
	if err != nil {
		return
	}
	watcher, err := lc.WatchIPNBus(n.ctx, ipn.NotifyInitialState|ipn.NotifyInitialStatus|ipn.NotifyPeerChanges|ipn.NotifyInitialOutgoingFiles)
	n.ensureListener()
	if err != nil {
		n.emit("status", map[string]any{"state": "Unavailable", "connected": false})
		return
	}
	defer watcher.Close()
	for {
		note, err := watcher.Next()
		if err != nil {
			return
		}
		if note.BrowseToURL != nil && *note.BrowseToURL != "" {
			n.emit("auth", map[string]string{"url": *note.BrowseToURL})
		}
		n.emit("status", n.status())
		n.ensureListener()
	}
}
func (n *Node) getServer(ctx context.Context) (*tsnet.Server, error) {
	select {
	case <-n.ready:
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.closed {
		return nil, errors.New("node closed")
	}
	if n.startErr != nil {
		return nil, n.startErr
	}
	if n.server == nil {
		return nil, errors.New("node not started")
	}
	return n.server, nil
}
func (n *Node) Close() {
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return
	}
	n.closed = true
	n.listenWanted = false
	n.listenGeneration++
	s := n.server
	l := n.listener
	n.listener = nil
	n.mu.Unlock()
	n.stop()
	if l != nil {
		l.Close()
	}
	n.cancelMu.Lock()
	for _, c := range n.transfers {
		c()
	}
	for _, c := range n.chatRequests {
		c()
	}
	n.cancelMu.Unlock()
	n.mu.Lock()
	started := n.started
	n.mu.Unlock()
	if started {
		<-n.ready
		n.mu.Lock()
		s = n.server
		n.mu.Unlock()
	}
	if s != nil {
		ctx, c := context.WithTimeout(context.Background(), 5*time.Second)
		defer c()
		n.setReceivingOn(ctx, s, false)
		s.Close()
	}
	// The adapter is process-wide because the Android app owns one live node.
	// Release closures as well as per-backend gates after orderly teardown.
	taildrop.SetVoxReceiveHooks(nil)
}
func (n *Node) status() map[string]any {
	n.mu.Lock()
	s := n.server
	closed := n.closed
	err := n.startErr
	name := n.name
	n.mu.Unlock()
	out := map[string]any{"state": "Starting", "connected": false, "name": name, "nodeId": "", "version": "1.106.7", "receiveDefaultOff": true, "notificationPort": 8765}
	if closed {
		out["state"] = "Stopped"
		return out
	}
	if err != nil {
		out["state"] = "Error"
		out["errorCategory"] = errorCategory(err)
		return out
	}
	select {
	case <-n.ready:
	default:
		return out
	}
	if s == nil {
		return out
	}
	ctx, c := context.WithTimeout(n.ctx, 3*time.Second)
	defer c()
	lc, e := s.LocalClient()
	if e != nil {
		return out
	}
	st, e := lc.Status(ctx)
	if e != nil {
		return out
	}
	out["state"] = st.BackendState
	out["connected"] = st.BackendState == "Running"
	if st.Self != nil {
		out["nodeId"] = string(st.Self.ID)
		out["name"] = strings.TrimSuffix(st.Self.DNSName, ".")
	}
	return out
}

type command struct {
	Op               string              `json:"op"`
	Enabled          bool                `json:"enabled"`
	StorageReady     bool                `json:"storageReady"`
	PeerID           string              `json:"peerID"`
	Path             string              `json:"path"`
	Body             json.RawMessage     `json:"body"`
	Authorization    string              `json:"authorization"`
	Name             string              `json:"name"`
	SpoolName        string              `json:"spoolName"`
	Interfaces       []interfaceSnapshot `json:"interfaces"`
	DefaultInterface string              `json:"defaultInterface"`
	Gateway          string              `json:"gateway"`
	TimeoutMs        int                 `json:"timeoutMs"`
}

func (n *Node) Command(raw string) string {
	var cmd command
	if len(raw) > maxNotificationBytes*2 || json.Unmarshal([]byte(raw), &cmd) != nil {
		return failure(errors.New("invalid command"))
	}
	if cmd.Op == "network" {
		return n.network(cmd)
	}
	if cmd.Op == "status" {
		out := n.status()
		out["ok"] = true
		return encode(out)
	}
	if cmd.Op == "listen" {
		n.mu.Lock()
		if cmd.Enabled == n.listenWanted {
			n.mu.Unlock()
			n.ensureListener()
			return `{"ok":true}`
		}
		n.listenWanted = cmd.Enabled
		n.listenGeneration++
		n.listenOpening = false
		l := n.listener
		n.listener = nil
		n.mu.Unlock()
		if l != nil {
			l.Close()
		}
		if cmd.Enabled {
			n.ensureListener()
		}
		return `{"ok":true}`
	}
	if cmd.Op == "cancelNotifications" {
		n.requestMu.Lock()
		for _, cancel := range n.requests {
			cancel()
		}
		n.requestMu.Unlock()
		return `{"ok":true}`
	}
	if cmd.Op == "waiting" {
		n.receiptMu.Lock()
		defer n.receiptMu.Unlock()
		items := make([]*receipt, 0)
		for _, r := range n.receipts {
			if r.State == "received" {
				copy := *r
				copy.SourcePath = ""
				items = append(items, &copy)
			}
		}
		return encode(map[string]any{"ok": true, "files": items})
	}
	if cmd.Op == "delete" || cmd.Op == "deleteFile" {
		name := cmd.SpoolName
		if name == "" {
			name = cmd.Name
		}
		return n.deleteReceipt(name)
	}
	timeout := 15 * time.Second
	if cmd.TimeoutMs > 0 {
		ms := cmd.TimeoutMs
		if ms > 15000 {
			ms = 15000
		}
		timeout = time.Duration(ms) * time.Millisecond
	}
	ctx, cancel := context.WithTimeout(n.ctx, timeout)
	defer cancel()
	if cmd.Op == "request" || cmd.Op == "probe" {
		id := uuid()
		n.requestMu.Lock()
		n.requests[id] = cancel
		n.requestMu.Unlock()
		defer func() { n.requestMu.Lock(); delete(n.requests, id); n.requestMu.Unlock() }()
	}
	s, err := n.getServer(ctx)
	if err != nil {
		return failure(err)
	}
	lc, err := s.LocalClient()
	if err != nil {
		return failure(err)
	}
	switch cmd.Op {
	case "login":
		err = lc.StartLoginInteractive(ctx)
	case "rename":
		if len(cmd.Name) == 0 || len(cmd.Name) > 63 || strings.ContainsAny(cmd.Name, " /\\\t\r\n") {
			return failure(errors.New("invalid node name"))
		}
		_, err = lc.EditPrefs(ctx, &ipn.MaskedPrefs{Prefs: ipn.Prefs{Hostname: cmd.Name}, HostnameSet: true})
		if err == nil {
			n.mu.Lock()
			n.name = cmd.Name
			n.mu.Unlock()
		}
	case "receive":
		err = n.setReceivingOn(ctx, s, cmd.Enabled && cmd.StorageReady)
	case "peers":
		st, e := lc.Status(ctx)
		if e != nil {
			return failure(e)
		}
		peers := make([]map[string]any, 0)
		for _, p := range st.Peer {
			if st.Self != nil && p.ID == st.Self.ID {
				continue
			}
			peers = append(peers, map[string]any{"id": string(p.ID), "name": strings.TrimSuffix(p.DNSName, "."), "hostname": p.HostName, "online": p.Online, "lastSeen": p.LastSeen, "ips": p.TailscaleIPs})
		}
		return encode(map[string]any{"ok": true, "peers": peers})
	case "targets":
		fs, e := lc.FileTargets(ctx)
		if e != nil {
			return failure(e)
		}
		st, e := lc.Status(ctx)
		if e != nil {
			return failure(e)
		}
		targets := make([]map[string]any, 0)
		if st.Self == nil {
			return failure(errors.New("no local identity"))
		}
		if st.Self.Tags != nil && st.Self.Tags.Len() > 0 {
			return failure(errors.New("ordinary Taildrop requires a personal untagged node"))
		}
		for _, f := range fs {
			if f.Node.StableID == st.Self.ID || len(f.Node.Tags) > 0 || f.Node.User != st.Self.UserID {
				continue
			}
			targets = append(targets, map[string]any{"id": string(f.Node.StableID), "name": strings.TrimSuffix(f.Node.Name, "."), "online": f.Node.Online, "hostname": f.Node.ComputedName})
		}
		return encode(map[string]any{"ok": true, "targets": targets})
	case "request", "probe":
		return n.request(ctx, s, cmd)
	default:
		return failure(errors.New("unsupported native command"))
	}
	if err != nil {
		return failure(err)
	}
	return `{"ok":true}`
}
func (n *Node) network(cmd command) string {
	var out []netmon.Interface
	for _, i := range cmd.Interfaces {
		var addrs []net.Addr
		for _, a := range i.Addresses {
			ip, pfx, e := net.ParseCIDR(a)
			if e == nil {
				pfx.IP = ip
				addrs = append(addrs, pfx)
			}
		}
		out = append(out, netmon.Interface{Interface: &net.Interface{Name: i.Name, Index: i.Index, MTU: i.MTU, Flags: net.Flags(i.Flags)}, AltAddrs: addrs})
	}
	interfaceData.Store(&out)
	setAndroidRoute(cmd.DefaultInterface, cmd.Gateway)
	n.mu.Lock()
	s := n.server
	n.mu.Unlock()
	select {
	case <-n.ready:
		if s != nil && s.Sys() != nil {
			if mon, ok := s.Sys().NetMon.GetOK(); ok {
				mon.InjectEvent()
			}
		}
	default:
	}
	return `{"ok":true}`
}
func (n *Node) setReceivingOn(ctx context.Context, s *tsnet.Server, enabled bool) error {
	lc, err := s.LocalClient()
	if err != nil {
		return err
	}
	r, err := http.NewRequestWithContext(ctx, http.MethodPost, "http://local-tailscaled.sock/localapi/v0/vox-taildrop-receive?enabled="+fmt.Sprint(enabled), nil)
	if err != nil {
		return err
	}
	resp, err := lc.DoLocalRequest(r)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusNoContent {
		return errors.New("receive control rejected")
	}
	return nil
}
func (n *Node) openListener(gen uint64) {
	defer func() {
		n.mu.Lock()
		if gen == n.listenGeneration {
			n.listenOpening = false
		}
		n.mu.Unlock()
	}()
	ctx, c := context.WithTimeout(n.ctx, 30*time.Second)
	defer c()
	s, err := n.getServer(ctx)
	if err != nil {
		return
	}
	if _, err = s.Up(ctx); err != nil {
		return
	}
	l, err := s.Listen("tcp", ":"+notificationPort)
	if err != nil {
		return
	}
	n.mu.Lock()
	if n.closed || !n.listenWanted || gen != n.listenGeneration {
		n.mu.Unlock()
		l.Close()
		return
	}
	n.listener = l
	n.mu.Unlock()
	srv := &http.Server{Handler: http.HandlerFunc(n.serveRequest), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 20 * time.Second, IdleTimeout: 20 * time.Second, MaxHeaderBytes: 16 << 10}
	srv.Serve(l)
}
func (n *Node) ensureListener() {
	n.mu.Lock()
	if n.closed || !n.listenWanted || n.listener != nil || n.listenOpening {
		n.mu.Unlock()
		return
	}
	n.listenOpening = true
	gen := n.listenGeneration
	n.mu.Unlock()
	go n.openListener(gen)
}
func (n *Node) serveRequest(w http.ResponseWriter, r *http.Request) {
	n.mu.Lock()
	enabled := n.listenWanted && !n.closed
	s := n.server
	n.mu.Unlock()
	if !enabled || s == nil {
		http.Error(w, "receiving disabled", http.StatusServiceUnavailable)
		return
	}
	ctx, c := context.WithTimeout(r.Context(), 10*time.Second)
	defer c()
	lc, e := s.LocalClient()
	if e != nil {
		http.Error(w, "unavailable", 503)
		return
	}
	who, e := lc.WhoIs(ctx, r.RemoteAddr)
	if e != nil || who.Node == nil {
		http.Error(w, "unauthorized", 401)
		return
	}
	body, e := io.ReadAll(io.LimitReader(r.Body, maxNotificationBytes+1))
	if e != nil || len(body) > maxNotificationBytes {
		http.Error(w, "invalid request", 413)
		return
	}
	peerName := who.Node.Name
	if peerName == "" {
		peerName = who.Node.ComputedName
	}
	result, e := n.emit("request", map[string]any{"peerID": string(who.Node.StableID), "peerName": notificationPeerName(peerName), "path": r.URL.Path, "method": r.Method, "body": string(body), "authorization": r.Header.Get("Authorization")})
	if e != nil {
		http.Error(w, "persistence unavailable", 503)
		return
	}
	var response struct {
		Status int             `json:"status"`
		Body   json.RawMessage `json:"body"`
	}
	if json.Unmarshal([]byte(result), &response) != nil || response.Status < 100 || response.Status > 599 {
		http.Error(w, "invalid application response", 503)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(response.Status)
	if len(response.Body) > 0 {
		var text string
		if json.Unmarshal(response.Body, &text) == nil {
			io.WriteString(w, text)
		} else {
			w.Write(response.Body)
		}
	}
}

// Names shown in pairing approval come from WhoIs, never request JSON. Remove
// control/format characters and bound the label before crossing the UI bridge.
func notificationPeerName(name string) string {
	var clean []rune
	for _, r := range strings.TrimSpace(name) {
		if unicode.IsControl(r) || unicode.Is(unicode.Cf, r) {
			continue
		}
		clean = append(clean, r)
		if len(clean) == 128 {
			break
		}
	}
	return strings.TrimSuffix(strings.TrimSpace(string(clean)), ".")
}

func (n *Node) request(ctx context.Context, s *tsnet.Server, cmd command) string {
	lc, e := s.LocalClient()
	if e != nil {
		return failure(e)
	}
	st, e := lc.Status(ctx)
	if e != nil {
		return failure(e)
	}
	var ip netip.Addr
	for _, p := range st.Peer {
		if string(p.ID) == cmd.PeerID && len(p.TailscaleIPs) > 0 {
			ip = p.TailscaleIPs[0]
			break
		}
	}
	if !ip.IsValid() {
		return failure(errors.New("selected peer unavailable"))
	}
	path := cmd.Path
	if path == "" {
		path = "/vox/v1/capabilities"
	}
	if !strings.HasPrefix(path, "/") || strings.HasPrefix(path, "//") {
		return failure(errors.New("invalid path"))
	}
	conn, e := s.Dial(ctx, "tcp", net.JoinHostPort(ip.String(), notificationPort))
	if e != nil {
		return failure(e)
	}
	defer conn.Close()
	who, e := lc.WhoIs(ctx, conn.RemoteAddr().String())
	if e != nil || who.Node == nil || string(who.Node.StableID) != cmd.PeerID {
		return failure(errors.New("peer identity mismatch"))
	}
	body := string(cmd.Body)
	var text string
	if json.Unmarshal(cmd.Body, &text) == nil {
		body = text
	}
	if body == "null" {
		body = ""
	}
	method := http.MethodPost
	if cmd.Op == "probe" {
		method = http.MethodGet
		body = ""
	}
	used := false
	transport := &http.Transport{DisableKeepAlives: true, Proxy: nil, DialContext: func(context.Context, string, string) (net.Conn, error) {
		if used {
			return nil, errors.New("connection already used")
		}
		used = true
		return conn, nil
	}}
	defer transport.CloseIdleConnections()
	req, e := http.NewRequestWithContext(ctx, method, "http://"+net.JoinHostPort(ip.String(), notificationPort)+path, strings.NewReader(body))
	if e != nil {
		return failure(e)
	}
	req.Header.Set("Content-Type", "application/json")
	if cmd.Authorization != "" {
		req.Header.Set("Authorization", cmd.Authorization)
	}
	res, e := (&http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}).Do(req)
	if e != nil {
		return failure(e)
	}
	defer res.Body.Close()
	bytes, e := io.ReadAll(io.LimitReader(res.Body, maxNotificationBytes+1))
	if e != nil || len(bytes) > maxNotificationBytes {
		return failure(errors.New("invalid response"))
	}
	return encode(map[string]any{"ok": true, "status": res.StatusCode, "body": string(bytes), "peerID": cmd.PeerID})
}
func uuid() string               { var b [16]byte; rand.Read(b[:]); return hex.EncodeToString(b[:]) }
func (n *Node) inboxDir() string { return filepath.Join(filepath.Dir(n.dir), "taildrop-native-inbox") }
func (n *Node) saveReceiptsLocked() error {
	b, e := json.Marshal(n.receipts)
	if e != nil {
		return e
	}
	return n.state.Write(receiptKey, b)
}
func (n *Node) loadReceipts() error {
	b, e := n.state.Read(receiptKey)
	if e != nil {
		return e
	}
	if len(b) == 0 {
		return nil
	}
	if e = json.Unmarshal(b, &n.receipts); e != nil {
		return errors.New("receipt state corrupt")
	}
	for _, r := range n.receipts {
		if r.State == "committing" {
			dst := filepath.Join(n.inboxDir(), r.SpoolName)
			if _, e := os.Stat(dst); e == nil {
				r.State = "received"
			} else if r.SourcePath != "" {
				if e = os.Rename(r.SourcePath, dst); e == nil {
					r.State = "received"
				}
			}
		} else if r.State == "receiving" {
			r.State = "interrupted"
		}
	}
	return n.saveReceiptsLocked()
}
func (n *Node) beginIncoming(peerID, name string, size, offset int64) (string, error) {
	if e := n.checkIncomingQuota(); e != nil {
		return "", e
	}
	n.receiptMu.Lock()
	now := time.Now().UnixMilli()
	for id, r := range n.receipts {
		if r.State == "interrupted" && now-r.At > time.Hour.Milliseconds() {
			delete(n.receipts, id)
			continue
		}
		if offset > 0 && r.PeerID == peerID && r.Name == name && r.State == "interrupted" {
			r.State = "receiving"
			if size >= 0 {
				r.Size = size + offset
			}
			r.At = now
			e := n.saveReceiptsLocked()
			copy := *r
			n.receiptMu.Unlock()
			if e != nil {
				return id, e
			}
			raw, e := n.emit("incoming", copy)
			return id, requireACK(raw, e)
		}
	}
	if len(n.receipts) >= 1000 {
		n.receiptMu.Unlock()
		return "", errors.New("receive history full")
	}
	id := uuid()
	if size >= 0 {
		size += offset
	}
	n.receipts[id] = &receipt{ID: id, PeerID: peerID, Name: name, Size: size, SpoolName: id + ".bin", State: "receiving", At: now}
	e := n.saveReceiptsLocked()
	copy := *n.receipts[id]
	n.receiptMu.Unlock()
	if e != nil {
		return id, e
	}
	raw, e := n.emit("incoming", copy)
	return id, requireACK(raw, e)
}
func (n *Node) incomingProgress(id string, received int64) {
	if id == "" {
		return
	}
	now := time.Now()
	if last, ok := n.lastProgress.Load(id); ok && now.Sub(last.(time.Time)) < 500*time.Millisecond {
		return
	}
	n.lastProgress.Store(id, now)
	n.emit("progress", map[string]any{"id": id, "bytes": received, "total": -1, "direction": "incoming"})
}
func (n *Node) completeIncoming(id, peerID, name, path string, size int64) error {
	defer n.lastProgress.Delete(id)
	n.receiptMu.Lock()
	r := n.receipts[id]
	if r == nil {
		n.receiptMu.Unlock()
		return errors.New("receipt missing")
	}
	r.State = "committing"
	r.SourcePath = path
	r.Size = size
	e := n.saveReceiptsLocked()
	n.receiptMu.Unlock()
	if e != nil {
		return e
	}
	f, e := os.OpenFile(path, os.O_RDWR, 0)
	if e != nil {
		return e
	}
	e = f.Sync()
	f.Close()
	if e != nil {
		return e
	}
	dst := filepath.Join(n.inboxDir(), r.SpoolName)
	if e = os.Rename(path, dst); e != nil {
		return e
	}
	n.receiptMu.Lock()
	r.State = "received"
	r.SourcePath = ""
	e = n.saveReceiptsLocked()
	copy := *r
	n.receiptMu.Unlock()
	if e != nil {
		return e
	}
	raw, e := n.emit("incoming", copy)
	return requireACK(raw, e)
}
func (n *Node) failIncoming(id string, e error) {
	n.receiptMu.Lock()
	var update *receipt
	if r := n.receipts[id]; r != nil && r.State == "receiving" {
		r.State = "interrupted"
		n.saveReceiptsLocked()
		copy := *r
		update = &copy
	}
	n.receiptMu.Unlock()
	if update != nil {
		n.emit("incoming", update)
	}
	n.lastProgress.Delete(id)
}
func (n *Node) deleteReceipt(name string) string {
	n.receiptMu.Lock()
	defer n.receiptMu.Unlock()
	for id, r := range n.receipts {
		if r.SpoolName == name || id == name {
			if r.State != "received" {
				return failure(errors.New("file not complete"))
			}
			if e := os.Remove(filepath.Join(n.inboxDir(), r.SpoolName)); e != nil && !os.IsNotExist(e) {
				return failure(e)
			}
			delete(n.receipts, id)
			if e := n.saveReceiptsLocked(); e != nil {
				return failure(e)
			}
			return `{"ok":true}`
		}
	}
	return failure(os.ErrNotExist)
}
func (n *Node) ReceiveFile(name string, ownedFD int) string {
	f := os.NewFile(uintptr(ownedFD), "vox-export")
	if f == nil {
		return failure(errors.New("invalid destination descriptor"))
	}
	defer f.Close()
	n.receiptMu.Lock()
	var selected *receipt
	for _, r := range n.receipts {
		if r.SpoolName == name && r.State == "received" {
			copy := *r
			selected = &copy
			break
		}
	}
	n.receiptMu.Unlock()
	if selected == nil {
		return failure(os.ErrNotExist)
	}
	src, e := os.Open(filepath.Join(n.inboxDir(), selected.SpoolName))
	if e != nil {
		return failure(e)
	}
	defer src.Close()
	size, e := io.CopyBuffer(f, src, make([]byte, 64<<10))
	if e != nil {
		return failure(e)
	}
	return encode(map[string]any{"ok": true, "bytes": size})
}
func (n *Node) Cancel(id string) {
	n.cancelMu.Lock()
	if c := n.transfers[id]; c != nil {
		c()
	}
	if c := n.callRequests[id]; c != nil {
		c()
	}
	if c := n.chatRequests[id]; c != nil {
		c()
	}
	n.cancelMu.Unlock()
}
func (n *Node) SendFile(id, target, name string, size int64, ownedFD int) {
	n.SendFileWithRecovery(id, target, name, size, ownedFD, false)
}

// SendFileWithRecovery uses a fresh PeerAPI connection for an explicit RACK trial.
func (n *Node) SendFileWithRecovery(id, target, name string, size int64, ownedFD int, rack bool) {
	f := os.NewFile(uintptr(ownedFD), "vox-outgoing")
	if f == nil {
		n.outgoing(id, "failed", 0, errors.New("invalid source descriptor"))
		return
	}
	ctx, cancel := context.WithTimeout(n.ctx, 30*time.Minute)
	n.cancelMu.Lock()
	if _, exists := n.transfers[id]; exists || n.callRequests[id] != nil || n.chatRequests[id] != nil {
		n.cancelMu.Unlock()
		cancel()
		f.Close()
		return
	}
	n.transfers[id] = cancel
	n.cancelMu.Unlock()
	go func() {
		defer cancel()
		defer f.Close()
		defer func() { n.cancelMu.Lock(); delete(n.transfers, id); n.cancelMu.Unlock() }()
		stop := context.AfterFunc(ctx, func() { f.Close() })
		defer stop()
		s, e := n.getServer(ctx)
		if e != nil {
			n.outgoing(id, "failed", 0, e)
			return
		}
		lc, e := s.LocalClient()
		if e != nil {
			n.outgoing(id, "failed", 0, e)
			return
		}
		restore, err := n.beginSendMode(s, rack)
		if err != nil {
			n.outgoing(id, "failed", 0, err)
			return
		}
		reader := &progressReader{r: f}
		stats := newSendStats(s, lc, target)
		stopStats := stats.monitor(ctx, reader, func(event map[string]any) {
			event["id"], event["total"], event["direction"] = id, size, "outgoing"
			n.emit("progress", event)
		})
		func() {
			defer restore()
			e = lc.PushFile(ctx, stableNodeID(target), size, name, reader)
		}()
		ended := time.Now()
		stopStats()
		sent := reader.bytes.Load()
		state := "accepted"
		if e != nil {
			state = "uncertain"
			if errors.Is(ctx.Err(), context.Canceled) {
				state = "canceled"
			} else if sent == 0 {
				state = "failed"
			}
		}
		event := stats.sample(ctx, ended, sent, true)
		event["id"], event["state"], event["errorCategory"] = id, state, errorCategory(e)
		n.emit("outgoing", event)
	}()
}
func (n *Node) outgoing(id, state string, bytes int64, e error) {
	n.emit("outgoing", map[string]any{"id": id, "state": state, "bytes": bytes, "errorCategory": errorCategory(e)})
}
func (n *Node) checkIncomingQuota() error {
	free, e := freeBytes(n.dir)
	if e != nil {
		return e
	}
	if free < 256<<20 {
		return errors.New("insufficient free storage")
	}
	var total int64
	for _, root := range []string{n.inboxDir(), filepath.Join(n.dir, "files"), filepath.Join(filepath.Dir(filepath.Dir(n.dir)), "taildrop")} {
		filepath.WalkDir(root, func(path string, d os.DirEntry, e error) error {
			if e == nil && !d.IsDir() {
				if f, e := d.Info(); e == nil {
					total += f.Size()
				}
			}
			return nil
		})
	}
	if total >= 2<<30 {
		return errors.New("combined private transfer quota full")
	}
	return nil
}

// URL escaping is handled by upstream PushFile; never interpret filenames as paths.
var _ = url.PathEscape
