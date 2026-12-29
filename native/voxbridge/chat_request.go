package voxbridge

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"hash"
	"io"
	"mime"
	"net"
	"net/http"
	"net/netip"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const chatPort = 8767
const maxChatUpload = 25 << 20
const maxChatBody = 512 << 10
const maxChatReply = 1 << 20
const maxChatStream = 32 << 20
const maxChatRequestMetadata = 4 << 20 // A JSON-escaped maxChatBody can occupy six bytes per byte.
const maxChatRequests = 6
const chatPrefix = "/voxchat/v1"

var chatUUID = regexp.MustCompile(`^[a-f0-9]{8}-[a-f0-9]{4}-[1-8][a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$`)
var chatSessionPath = regexp.MustCompile(`^/voxchat/v1/sessions/([a-f0-9-]+)$`)
var chatRunPath = regexp.MustCompile(`^/voxchat/v1/runs/([a-f0-9-]+)(/(?:events|stop))?$`)

type chatRequest struct {
	ID            string `json:"id"`
	PeerID        string `json:"peerID"`
	Port          int    `json:"port"`
	Method        string `json:"method"`
	Path          string `json:"path"`
	Authorization string `json:"authorization"`
	AuthMode      string `json:"authMode,omitempty"`
	Body          string `json:"body"`
	Metadata      string `json:"metadata"`
	Size          int64  `json:"size"`
	SHA256        string `json:"sha256"`
	TimeoutMs     int64  `json:"timeoutMs"`
}

type chatUploadMetadata struct {
	ID        string `json:"id"`
	SessionID string `json:"session_id"`
	Name      string `json:"name"`
	MIME      string `json:"mime"`
	Size      int64  `json:"size"`
	SHA256    string `json:"sha256"`
}

// HTTP may deliver an early response while its request writer is still exiting.
// Protect the upload digest so that such a response is rejected without a race.
type chatUploadDigest struct {
	mu    sync.Mutex
	hash  hash.Hash
	count int64
}

func (d *chatUploadDigest) Write(data []byte) (int, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	n, err := d.hash.Write(data)
	d.count += int64(n)
	return n, err
}

func (d *chatUploadDigest) snapshot() (int64, string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.count, hex.EncodeToString(d.hash.Sum(nil))
}

func chatFailure(err error) string {
	return encode(map[string]any{"ok": false, "status": 0, "body": "", "bytes": int64(0), "sha256": "", "error": safeError(err)})
}

func decodeChatJSON(raw string, value any) error {
	d := json.NewDecoder(strings.NewReader(raw))
	d.DisallowUnknownFields()
	if err := d.Decode(value); err != nil {
		return err
	}
	if err := d.Decode(new(any)); err != io.EOF {
		return errors.New("unexpected JSON suffix")
	}
	return nil
}

// chatRoute recognizes only the mobile helper API. It cannot become a generic proxy.
func chatRoute(method, path string) (upload, stream bool, err error) {
	plain, query, hasQuery := strings.Cut(path, "?")
	if len(path) > 256 || strings.ContainsAny(path, "\r\n#%\\") {
		return false, false, errors.New("invalid chat path")
	}
	if matches := chatRunPath.FindStringSubmatch(plain); len(matches) != 0 && chatUUID.MatchString(matches[1]) {
		switch matches[2] {
		case "/events":
			if method != http.MethodGet {
				break
			}
			if hasQuery {
				if !strings.HasPrefix(query, "after=") || strings.ContainsAny(query, "&;+") {
					break
				}
				sequence := strings.TrimPrefix(query, "after=")
				if sequence == "" || (len(sequence) > 1 && sequence[0] == '0') {
					break
				}
				if _, e := strconv.ParseUint(sequence, 10, 63); e != nil {
					break
				}
			}
			return false, true, nil
		case "/stop":
			if method == http.MethodPost && !hasQuery {
				return false, false, nil
			}
		case "":
			if method == http.MethodGet && !hasQuery {
				return false, false, nil
			}
		}
		return false, false, errors.New("invalid chat run operation")
	}
	if hasQuery {
		return false, false, errors.New("unsupported chat query")
	}
	if matches := chatSessionPath.FindStringSubmatch(plain); len(matches) != 0 && chatUUID.MatchString(matches[1]) && method == http.MethodGet {
		return false, false, nil
	}
	if method == http.MethodGet {
		switch plain {
		case chatPrefix + "/health", chatPrefix + "/models", chatPrefix + "/presets", chatPrefix + "/sessions":
			return false, false, nil
		}
	}
	if method == http.MethodPost {
		switch plain {
		case chatPrefix + "/uploads":
			return true, false, nil
		case chatPrefix + "/sessions", chatPrefix + "/runs":
			return false, false, nil
		}
	}
	return false, false, errors.New("unsupported chat operation")
}

func parseChatRequest(raw string, hasFD bool) (chatRequest, error) {
	var cmd chatRequest
	if len(raw) > maxChatRequestMetadata || decodeChatJSON(raw, &cmd) != nil {
		return cmd, errors.New("invalid chat request metadata")
	}
	if !chatUUID.MatchString(cmd.ID) || cmd.PeerID == "" || len(cmd.PeerID) > 256 || strings.ContainsAny(cmd.PeerID, " \t\r\n") || cmd.Port != chatPort {
		return cmd, errors.New("invalid chat target")
	}
	if !desktopRequestAuth(cmd.AuthMode, cmd.Authorization) {
		return cmd, errors.New("invalid chat credential")
	}
	upload, stream, err := chatRoute(cmd.Method, cmd.Path)
	if err != nil {
		return cmd, err
	}
	if hasFD != (upload || stream) {
		return cmd, errors.New("invalid chat descriptor use")
	}
	if cmd.TimeoutMs < 0 || cmd.TimeoutMs > 20*60*1000 {
		return cmd, errors.New("invalid chat timeout")
	}
	if cmd.TimeoutMs == 0 {
		cmd.TimeoutMs = 60_000
		if upload {
			cmd.TimeoutMs = 120_000
		} else if stream {
			cmd.TimeoutMs = 20 * 60 * 1000
		}
	}
	if upload {
		if cmd.Body != "" || cmd.Size <= 0 || cmd.Size > maxChatUpload || !callSHA256.MatchString(cmd.SHA256) || len(cmd.Metadata) > 10923 || !callMetadataHeader.MatchString(cmd.Metadata) {
			return cmd, errors.New("invalid chat upload")
		}
		metadata, err := base64.RawURLEncoding.DecodeString(cmd.Metadata)
		var fields chatUploadMetadata
		if err != nil || len(metadata) > 8<<10 || base64.RawURLEncoding.EncodeToString(metadata) != cmd.Metadata || decodeChatJSON(string(metadata), &fields) != nil || !chatUUID.MatchString(fields.ID) || !chatUUID.MatchString(fields.SessionID) || fields.Name == "" || len(fields.Name) > 1024 || strings.ContainsAny(fields.Name, "\x00\r\n/\\") || fields.MIME == "" || len(fields.MIME) > 128 || strings.ContainsAny(fields.MIME, "\x00\r\n") || fields.Size != cmd.Size || fields.SHA256 != cmd.SHA256 {
			return cmd, errors.New("invalid chat upload metadata")
		}
	} else {
		if cmd.Metadata != "" || cmd.Size != 0 || cmd.SHA256 != "" {
			return cmd, errors.New("unexpected chat upload fields")
		}
		if cmd.Method == http.MethodGet {
			if cmd.Body != "" {
				return cmd, errors.New("unexpected chat GET body")
			}
		} else {
			var body map[string]json.RawMessage
			if cmd.Body == "" || len(cmd.Body) > maxChatBody || json.Unmarshal([]byte(cmd.Body), &body) != nil || body == nil {
				return cmd, errors.New("invalid chat JSON body")
			}
			if strings.HasSuffix(cmd.Path, "/stop") && len(body) != 0 {
				return cmd, errors.New("unexpected chat stop fields")
			}
		}
	}
	return cmd, nil
}

// ChatRequest performs one private helper HTTP exchange on a worker thread.
// It adopts ownedFD on every path: upload source, SSE destination, or -1 for JSON.
// Cancelling this transport never implicitly requests a backend run stop.
func (n *Node) ChatRequest(requestJSON string, ownedFD int) string {
	if ownedFD < -1 {
		return chatFailure(errors.New("invalid chat descriptor"))
	}
	var file *os.File
	if ownedFD >= 0 {
		file = os.NewFile(uintptr(ownedFD), "vox-chat-stream")
		if file == nil {
			return chatFailure(errors.New("invalid chat descriptor"))
		}
		defer file.Close()
	}
	cmd, err := parseChatRequest(requestJSON, file != nil)
	if err != nil {
		return chatFailure(err)
	}
	ctx, cancel := context.WithTimeout(n.ctx, time.Duration(cmd.TimeoutMs)*time.Millisecond)
	defer cancel()
	n.cancelMu.Lock()
	if len(n.chatRequests) >= maxChatRequests || n.chatRequests[cmd.ID] != nil || n.callRequests[cmd.ID] != nil || n.transfers[cmd.ID] != nil {
		n.cancelMu.Unlock()
		return chatFailure(errors.New("chat request already active or busy"))
	}
	if n.chatRequests == nil {
		n.chatRequests = make(map[string]context.CancelFunc)
	}
	n.chatRequests[cmd.ID] = cancel
	n.cancelMu.Unlock()
	defer func() { n.cancelMu.Lock(); delete(n.chatRequests, cmd.ID); n.cancelMu.Unlock() }()
	if file != nil {
		stop := context.AfterFunc(ctx, func() { file.Close() })
		defer stop()
	}
	server, err := n.getServer(ctx)
	if err != nil {
		return chatFailure(err)
	}
	lc, err := server.LocalClient()
	if err != nil {
		return chatFailure(err)
	}
	status, err := lc.Status(ctx)
	if err != nil {
		return chatFailure(err)
	}
	if cmd.AuthMode == "tailnet" && desktopTailnetPeer(status, cmd.PeerID) == nil {
		return chatFailure(errors.New("selected chat peer is not a private tailnet desktop"))
	}
	var ip netip.Addr
	for _, peer := range status.Peer {
		if string(peer.ID) == cmd.PeerID && len(peer.TailscaleIPs) > 0 {
			ip = peer.TailscaleIPs[0]
			break
		}
	}
	if !ip.IsValid() {
		return chatFailure(errors.New("selected chat peer unavailable"))
	}
	address := net.JoinHostPort(ip.String(), fmt.Sprint(chatPort))
	conn, err := server.Dial(ctx, "tcp", address)
	if err != nil {
		return chatFailure(err)
	}
	defer conn.Close()
	who, err := lc.WhoIs(ctx, conn.RemoteAddr().String())
	if err != nil || who == nil || !desktopSocketIdentity(status, who.Node, cmd.PeerID, cmd.AuthMode) {
		return chatFailure(errors.New("chat peer identity mismatch"))
	}
	if err := ctx.Err(); err != nil {
		return chatFailure(err)
	}
	return performChatHTTP(ctx, conn, address, cmd, file)
}

// The socket must have passed WhoIs verification before entering this function.
func performChatHTTP(ctx context.Context, conn net.Conn, address string, cmd chatRequest, file *os.File) string {
	upload, stream, err := chatRoute(cmd.Method, cmd.Path)
	if err != nil {
		return chatFailure(err)
	}
	var body io.Reader
	sourceHash := &chatUploadDigest{hash: sha256.New()}
	if upload {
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
				return nil, errors.New("chat socket already consumed")
			}
			return selected, nil
		},
	}
	defer transport.CloseIdleConnections()
	req, err := http.NewRequestWithContext(ctx, cmd.Method, "http://"+address+cmd.Path, body)
	if err != nil {
		return chatFailure(err)
	}
	if cmd.Authorization != "" {
		req.Header.Set("Authorization", cmd.Authorization)
	}
	if upload {
		req.ContentLength = cmd.Size
		req.Header.Set("Content-Type", "application/octet-stream")
		req.Header.Set("X-Vox-Metadata", cmd.Metadata)
	} else if stream {
		req.Header.Set("Accept", "text/event-stream")
	} else if cmd.Body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	response, err := (&http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}).Do(req)
	if err != nil {
		return chatFailure(err)
	}
	defer response.Body.Close()
	success := response.StatusCode >= 200 && response.StatusCode < 300
	if success && upload {
		if count, digest := sourceHash.snapshot(); count != cmd.Size || digest != cmd.SHA256 {
			return chatFailure(errors.New("chat source length or hash changed"))
		}
	}
	if success && stream {
		kind, _, err := mime.ParseMediaType(response.Header.Get("Content-Type"))
		if err != nil || kind != "text/event-stream" || response.ContentLength > maxChatStream {
			return chatFailure(errors.New("invalid chat event response"))
		}
		hash := sha256.New()
		count, err := io.CopyBuffer(io.MultiWriter(file, hash), io.LimitReader(response.Body, maxChatStream), make([]byte, 64<<10))
		if err != nil {
			return chatFailure(err)
		}
		var extra [1]byte
		if n, err := io.ReadFull(response.Body, extra[:]); n != 0 || err != io.EOF {
			if err == nil {
				err = errors.New("chat event response too large")
			}
			return chatFailure(err)
		}
		if err := ctx.Err(); err != nil {
			return chatFailure(err)
		}
		return encode(map[string]any{"ok": true, "status": response.StatusCode, "body": "", "bytes": count, "sha256": hex.EncodeToString(hash.Sum(nil)), "error": ""})
	}
	data, err := io.ReadAll(io.LimitReader(response.Body, maxChatReply+1))
	if err != nil {
		return chatFailure(err)
	}
	if len(data) > maxChatReply {
		return chatFailure(errors.New("chat response metadata too large"))
	}
	if err := ctx.Err(); err != nil {
		return chatFailure(err)
	}
	var sent int64
	var sentHash string
	if success && upload {
		sent, sentHash = cmd.Size, cmd.SHA256
	}
	return encode(map[string]any{"ok": true, "status": response.StatusCode, "body": string(data), "bytes": sent, "sha256": sentHash, "error": ""})
}
