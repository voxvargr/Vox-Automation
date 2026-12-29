package voxbridge

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"regexp"
	"strings"
	"sync"
	"time"

	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tailcfg"
)

const callPort = 8766
const maxCallAudio = 512 << 20
const maxCallResult = 16 << 20
const maxCallMetadata = 64 << 10

var callJobPath = regexp.MustCompile(`^/voxcall/v1/jobs/[a-f0-9]{64}(?:/(?:text|json|ack))?$`)
var callRequestID = regexp.MustCompile(`^[a-f0-9]{8}-[a-f0-9]{4}-[1-8][a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$`)
var callSHA256 = regexp.MustCompile(`^[a-f0-9]{64}$`)
var callMetadataHeader = regexp.MustCompile(`^[A-Za-z0-9_-]+$`)
var callBearer = regexp.MustCompile(`^Bearer [A-Za-z0-9._~+/-]+={0,2}$`)

type callRequest struct {
	ID            string `json:"id"`
	PeerID        string `json:"peerID"`
	Port          int    `json:"port"`
	Method        string `json:"method"`
	Path          string `json:"path"`
	Authorization string `json:"authorization"`
	AuthMode      string `json:"authMode,omitempty"`
	Metadata      string `json:"metadata"`
	Size          int64  `json:"size"`
	MaxBytes      int64  `json:"maxBytes"`
	SHA256        string `json:"sha256"`
	TimeoutMs     int64  `json:"timeoutMs"`
	Body          string `json:"body"`
}

func callFailure(err error) string {
	return encode(map[string]any{"ok": false, "status": 0, "body": "", "bytes": int64(0), "sha256": "", "error": safeError(err)})
}

// Token-free mode is explicit. Missing credentials never downgrade a legacy request.
func desktopRequestAuth(mode, authorization string) bool {
	switch mode {
	case "", "bearer":
		return len(authorization) <= 512 && callBearer.MatchString(authorization)
	case "tailnet":
		return authorization == ""
	default:
		return false
	}
}

// These names come from the local Tailscale daemon, never from model/request text.
// Requiring exactly one host label excludes a shared node's foreign tailnet suffix.
func desktopTailnetName(name, suffix string) bool {
	name = strings.ToLower(strings.TrimSuffix(name, "."))
	suffix = strings.ToLower(strings.TrimSuffix(suffix, "."))
	if suffix == "" || !strings.HasSuffix(name, "."+suffix) {
		return false
	}
	host := strings.TrimSuffix(name, "."+suffix)
	if len(host) == 0 || len(host) > 63 || host[0] == '-' || host[len(host)-1] == '-' {
		return false
	}
	for _, c := range host {
		if (c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '-' {
			return false
		}
	}
	return true
}

func desktopTailnetPeer(status *ipnstate.Status, peerID string) *ipnstate.PeerStatus {
	if status == nil || status.CurrentTailnet == nil || status.Self == nil || status.Self.ID == "" ||
		!desktopTailnetName(status.Self.DNSName, status.CurrentTailnet.MagicDNSSuffix) {
		return nil
	}
	for _, peer := range status.Peer {
		if peer != nil && string(peer.ID) == peerID && peer.InNetworkMap && peer.AltSharerUserID == 0 &&
			desktopTailnetName(peer.DNSName, status.CurrentTailnet.MagicDNSSuffix) {
			return peer
		}
	}
	return nil
}

func desktopSocketIdentity(status *ipnstate.Status, node *tailcfg.Node, peerID, mode string) bool {
	if node == nil || string(node.StableID) != peerID {
		return false
	}
	if mode != "tailnet" {
		return true
	}
	peer := desktopTailnetPeer(status, peerID)
	return peer != nil && node.Sharer == 0 && !node.IsJailed &&
		strings.EqualFold(strings.TrimSuffix(peer.DNSName, "."), strings.TrimSuffix(node.Name, "."))
}

func parseCallRequest(raw string, hasFD bool) (callRequest, error) {
	var cmd callRequest
	if len(raw) > maxCallMetadata {
		return cmd, errors.New("call request metadata too large")
	}
	d := json.NewDecoder(strings.NewReader(raw))
	d.DisallowUnknownFields()
	if err := d.Decode(&cmd); err != nil {
		return cmd, errors.New("invalid call request")
	}
	if err := d.Decode(new(any)); err != io.EOF {
		return cmd, errors.New("invalid call request suffix")
	}
	if !callRequestID.MatchString(cmd.ID) || len(cmd.PeerID) == 0 || len(cmd.PeerID) > 256 || strings.ContainsAny(cmd.PeerID, " \t\r\n") || cmd.Port != callPort {
		return cmd, errors.New("invalid call target")
	}
	if cmd.Path != "/voxcall/v1/health" && cmd.Path != "/voxcall/v1/jobs" && !callJobPath.MatchString(cmd.Path) {
		return cmd, errors.New("invalid call path")
	}
	if !desktopRequestAuth(cmd.AuthMode, cmd.Authorization) {
		return cmd, errors.New("invalid call credential")
	}
	if cmd.SHA256 != "" && !callSHA256.MatchString(cmd.SHA256) {
		return cmd, errors.New("invalid call hash")
	}
	if cmd.TimeoutMs < 0 {
		return cmd, errors.New("invalid call timeout")
	}
	if cmd.TimeoutMs == 0 {
		cmd.TimeoutMs = 120_000
	}
	if cmd.TimeoutMs > 30*60*1000 {
		return cmd, errors.New("call timeout too long")
	}
	if cmd.Method == http.MethodPost && cmd.Path == "/voxcall/v1/jobs" {
		if !hasFD || cmd.Size <= 0 || cmd.Size > maxCallAudio || cmd.MaxBytes != 0 || cmd.Body != "" || cmd.SHA256 == "" || len(cmd.Metadata) > 10923 || !callMetadataHeader.MatchString(cmd.Metadata) {
			return cmd, errors.New("invalid call upload")
		}
		metadata, err := base64.RawURLEncoding.DecodeString(cmd.Metadata)
		var fields struct {
			Size   int64  `json:"size"`
			SHA256 string `json:"audio_sha256"`
		}
		if err != nil || len(metadata) > 8<<10 || json.Unmarshal(metadata, &fields) != nil || fields.Size != cmd.Size || fields.SHA256 != cmd.SHA256 {
			return cmd, errors.New("invalid call upload metadata")
		}
	} else if cmd.Method == http.MethodPost && strings.HasSuffix(cmd.Path, "/ack") {
		var ack map[string]any
		if hasFD || len(cmd.Body) == 0 || len(cmd.Body) > 1024 || json.Unmarshal([]byte(cmd.Body), &ack) != nil || ack == nil || cmd.Metadata != "" || cmd.Size != 0 || cmd.MaxBytes != 0 || cmd.SHA256 != "" {
			return cmd, errors.New("invalid call acknowledgement")
		}
	} else if cmd.Method == http.MethodGet && cmd.Path != "/voxcall/v1/jobs" && !strings.HasSuffix(cmd.Path, "/ack") {
		resultPath := strings.HasSuffix(cmd.Path, "/text") || strings.HasSuffix(cmd.Path, "/json")
		if hasFD != resultPath || cmd.Body != "" || cmd.Metadata != "" || cmd.Size != 0 {
			return cmd, errors.New("invalid call download")
		}
		if resultPath && (cmd.MaxBytes <= 0 || cmd.MaxBytes > maxCallResult) {
			return cmd, errors.New("invalid call download limit")
		}
		if !resultPath && (cmd.MaxBytes != 0 || cmd.SHA256 != "") {
			return cmd, errors.New("invalid call metadata request")
		}
	} else {
		return cmd, errors.New("unsupported call operation")
	}
	return cmd, nil
}

// CallRequest performs one bounded call-worker HTTP exchange on a worker thread.
// ownedFD is transferred to native and closed on every path, including validation
// failure. Use -1 for metadata GET and JSON acknowledgement requests. Audio and
// result bodies are streamed through this descriptor, never returned via JNI.
func (n *Node) CallRequest(requestJSON string, ownedFD int) string {
	if ownedFD < -1 {
		return callFailure(errors.New("invalid call descriptor"))
	}
	var file *os.File
	if ownedFD >= 0 {
		file = os.NewFile(uintptr(ownedFD), "vox-call-stream")
		if file == nil {
			return callFailure(errors.New("invalid call descriptor"))
		}
		defer file.Close()
	}
	cmd, err := parseCallRequest(requestJSON, file != nil)
	if err != nil {
		return callFailure(err)
	}
	ctx, cancel := context.WithTimeout(n.ctx, time.Duration(cmd.TimeoutMs)*time.Millisecond)
	defer cancel()
	n.cancelMu.Lock()
	if len(n.callRequests) >= 4 || n.callRequests[cmd.ID] != nil || n.chatRequests[cmd.ID] != nil || n.transfers[cmd.ID] != nil {
		n.cancelMu.Unlock()
		return callFailure(errors.New("call request already active or busy"))
	}
	if n.callRequests == nil {
		n.callRequests = make(map[string]context.CancelFunc)
	}
	n.callRequests[cmd.ID] = cancel
	n.cancelMu.Unlock()
	defer func() { n.cancelMu.Lock(); delete(n.callRequests, cmd.ID); n.cancelMu.Unlock() }()
	if file != nil {
		stop := context.AfterFunc(ctx, func() { file.Close() })
		defer stop()
	}
	server, err := n.getServer(ctx)
	if err != nil {
		return callFailure(err)
	}
	lc, err := server.LocalClient()
	if err != nil {
		return callFailure(err)
	}
	status, err := lc.Status(ctx)
	if err != nil {
		return callFailure(err)
	}
	if cmd.AuthMode == "tailnet" && desktopTailnetPeer(status, cmd.PeerID) == nil {
		return callFailure(errors.New("selected call peer is not a private tailnet desktop"))
	}
	var ip netip.Addr
	for _, peer := range status.Peer {
		if string(peer.ID) == cmd.PeerID && len(peer.TailscaleIPs) > 0 {
			ip = peer.TailscaleIPs[0]
			break
		}
	}
	if !ip.IsValid() {
		return callFailure(errors.New("selected call peer unavailable"))
	}
	address := net.JoinHostPort(ip.String(), fmt.Sprint(callPort))
	conn, err := server.Dial(ctx, "tcp", address)
	if err != nil {
		return callFailure(err)
	}
	defer conn.Close()
	who, err := lc.WhoIs(ctx, conn.RemoteAddr().String())
	if err != nil || who == nil || !desktopSocketIdentity(status, who.Node, cmd.PeerID, cmd.AuthMode) {
		return callFailure(errors.New("call peer identity mismatch"))
	}
	if err := ctx.Err(); err != nil {
		return callFailure(err)
	}
	return performCallHTTP(ctx, conn, address, cmd, file)
}

// The network socket must already have passed actual-peer identity verification.
func performCallHTTP(ctx context.Context, conn net.Conn, address string, cmd callRequest, file *os.File) string {
	var body io.Reader
	var sourceHash = sha256.New()
	if cmd.Method == http.MethodPost && file != nil {
		body = io.TeeReader(io.LimitReader(file, cmd.Size), sourceHash)
	} else if cmd.Body != "" {
		body = strings.NewReader(cmd.Body)
	}
	var used sync.Once
	transport := &http.Transport{
		DisableKeepAlives: true, DisableCompression: true, Proxy: nil,
		MaxResponseHeaderBytes: 32 << 10,
		DialContext: func(context.Context, string, string) (net.Conn, error) {
			var selected net.Conn
			used.Do(func() { selected = conn })
			if selected == nil {
				return nil, errors.New("call socket already consumed")
			}
			return selected, nil
		},
	}
	defer transport.CloseIdleConnections()
	req, err := http.NewRequestWithContext(ctx, cmd.Method, "http://"+address+cmd.Path, body)
	if err != nil {
		return callFailure(err)
	}
	if cmd.Authorization != "" {
		req.Header.Set("Authorization", cmd.Authorization)
	}
	if file != nil && cmd.Method == http.MethodPost {
		req.ContentLength = cmd.Size
		req.Header.Set("Content-Type", "application/octet-stream")
		req.Header.Set("X-Vox-Metadata", cmd.Metadata)
	} else if cmd.Body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	response, err := (&http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}).Do(req)
	if err != nil {
		return callFailure(err)
	}
	defer response.Body.Close()
	if response.StatusCode >= 200 && response.StatusCode < 300 && cmd.Method == http.MethodPost && file != nil && hex.EncodeToString(sourceHash.Sum(nil)) != cmd.SHA256 {
		return callFailure(errors.New("call source hash changed"))
	}
	if response.StatusCode >= 200 && response.StatusCode < 300 && cmd.Method == http.MethodGet && file != nil {
		headerHash := response.Header.Get("X-Content-SHA256")
		if !callSHA256.MatchString(headerHash) || (cmd.SHA256 != "" && headerHash != cmd.SHA256) {
			return callFailure(errors.New("call result hash missing or unexpected"))
		}
		if response.ContentLength < 0 || response.ContentLength > cmd.MaxBytes {
			return callFailure(errors.New("call result too large"))
		}
		hash := sha256.New()
		count, err := io.CopyBuffer(io.MultiWriter(file, hash), io.LimitReader(response.Body, response.ContentLength+1), make([]byte, 64<<10))
		if err != nil {
			return callFailure(err)
		}
		if count != response.ContentLength {
			return callFailure(errors.New("call result length mismatch"))
		}
		actualHash := hex.EncodeToString(hash.Sum(nil))
		if actualHash != headerHash {
			return callFailure(errors.New("call result hash mismatch"))
		}
		if err := ctx.Err(); err != nil {
			return callFailure(err)
		}
		return encode(map[string]any{"ok": true, "status": response.StatusCode, "body": "", "bytes": count, "sha256": actualHash})
	}
	data, err := io.ReadAll(io.LimitReader(response.Body, maxCallMetadata+1))
	if err != nil {
		return callFailure(err)
	}
	if len(data) > maxCallMetadata {
		return callFailure(errors.New("call response metadata too large"))
	}
	if err := ctx.Err(); err != nil {
		return callFailure(err)
	}
	var bytesSent int64
	var sentHash string
	if response.StatusCode >= 200 && response.StatusCode < 300 && cmd.Method == http.MethodPost && file != nil {
		bytesSent, sentHash = cmd.Size, cmd.SHA256
	}
	return encode(map[string]any{"ok": true, "status": response.StatusCode, "body": string(data), "bytes": bytesSent, "sha256": sentHash})
}
