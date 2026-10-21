package voxbridge

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"testing"

	"tailscale.com/feature"
	"tailscale.com/ipn"
)

type memoryState struct {
	mu   sync.Mutex
	data map[string][]byte
	fail bool
}

func (m *memoryState) Read(k string) ([]byte, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.fail {
		return nil, errors.New("locked keystore")
	}
	return append([]byte(nil), m.data[k]...), nil
}
func (m *memoryState) Write(k string, b []byte) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.fail {
		return errors.New("locked keystore")
	}
	m.data[k] = append([]byte(nil), b...)
	return nil
}

type callbacks struct {
	events []string
	accept bool
}

func (c *callbacks) OnEvent(k, v string) (string, error) {
	c.events = append(c.events, k)
	if c.accept {
		return `{"ok":true}`, nil
	}
	return `{"ok":false}`, nil
}
func testNode(t *testing.T) (*Node, *memoryState) {
	t.Helper()
	d := t.TempDir()
	s := &memoryState{data: make(map[string][]byte)}
	n := NewNode(filepath.Join(d, "node"), "vox-test", s, &callbacks{accept: true})
	os.MkdirAll(n.dir, 0700)
	os.MkdirAll(n.inboxDir(), 0700)
	return n, s
}
func TestStateErrorsNeverBecomeMissingIdentity(t *testing.T) {
	m := &memoryState{data: make(map[string][]byte)}
	s := &stateStore{state: m}
	if _, e := s.ReadState("unknown"); !errors.Is(e, ipn.ErrStateNotExist) {
		t.Fatal(e)
	}
	m.fail = true
	if _, e := s.ReadState("identity"); e == nil || errors.Is(e, ipn.ErrStateNotExist) {
		t.Fatal("key failure became missing identity")
	}
}
func TestRealTaildropFeatureRegistered(t *testing.T) {
	if !feature.IsRegistered("taildrop") {
		t.Fatal("Taildrop not registered")
	}
}
func TestRepeatedFilenameGetsDistinctDurableReceipts(t *testing.T) {
	n, _ := testNode(t)
	var ids []string
	for i := 0; i < 2; i++ {
		id, e := n.beginIncoming("peer", "same.txt", 3, 0)
		if e != nil {
			t.Fatal(e)
		}
		src := filepath.Join(n.dir, "same.txt")
		if e = os.WriteFile(src, []byte("abc"), 0600); e != nil {
			t.Fatal(e)
		}
		if e = n.completeIncoming(id, "peer", "same.txt", src, 3); e != nil {
			t.Fatal(e)
		}
		ids = append(ids, id)
	}
	if ids[0] == ids[1] {
		t.Fatal("intentional repeats collapsed")
	}
	var out struct {
		Files []receipt `json:"files"`
	}
	if e := json.Unmarshal([]byte(n.Command(`{"op":"waiting"}`)), &out); e != nil || len(out.Files) != 2 {
		t.Fatalf("waiting: %v %#v", e, out)
	}
}
func TestReceiptRecoveryAfterRenameBeforeFinalJournal(t *testing.T) {
	n, s := testNode(t)
	id, e := n.beginIncoming("peer", "file", 1, 0)
	if e != nil {
		t.Fatal(e)
	}
	r := n.receipts[id]
	r.State = "committing"
	r.SourcePath = filepath.Join(n.dir, "old")
	n.saveReceiptsLocked()
	os.WriteFile(filepath.Join(n.inboxDir(), r.SpoolName), []byte("x"), 0600)
	other := NewNode(n.dir, "vox-test", s, &callbacks{accept: true})
	if e = other.loadReceipts(); e != nil {
		t.Fatal(e)
	}
	if other.receipts[id].State != "received" {
		t.Fatal("lost completed receipt")
	}
}
func TestNoDurableACKDoesNotPretendAccepted(t *testing.T) {
	n, _ := testNode(t)
	id, e := n.beginIncoming("peer", "file", 1, 0)
	if e != nil {
		t.Fatal(e)
	}
	n.cb = &callbacks{}
	src := filepath.Join(n.dir, "original")
	os.WriteFile(src, []byte("x"), 0600)
	if e = n.completeIncoming(id, "peer", "file", src, 1); e == nil {
		t.Fatal("false success")
	}
	if _, e = os.Stat(filepath.Join(n.inboxDir(), n.receipts[id].SpoolName)); e != nil {
		t.Fatal("lost recoverable file")
	}
}
func TestFailedRequestDiagnosticsDoNotIncludeCredentials(t *testing.T) {
	if got := safeError(errors.New("private-secret and private-file-name")); got != "transport: unavailable" {
		t.Fatal(got)
	}
}
func TestNotificationCancelIsIsolatedFromFileSend(t *testing.T) {
	n, _ := testNode(t)
	request, cancelRequest := context.WithCancel(context.Background())
	defer cancelRequest()
	file, cancelFile := context.WithCancel(context.Background())
	defer cancelFile()
	n.requests["request"] = cancelRequest
	n.transfers["file"] = cancelFile
	n.Command(`{"op":"cancelNotifications"}`)
	if request.Err() == nil {
		t.Fatal("request not canceled")
	}
	if file.Err() != nil {
		t.Fatal("outgoing file canceled")
	}
}
func TestListenerConfigurationIsIdempotent(t *testing.T) {
	n, _ := testNode(t)
	defer n.stop()
	n.Command(`{"op":"listen","enabled":true}`)
	n.mu.Lock()
	generation := n.listenGeneration
	n.mu.Unlock()
	n.Command(`{"op":"listen","enabled":true}`)
	n.mu.Lock()
	defer n.mu.Unlock()
	if generation != n.listenGeneration {
		t.Fatal("same listen setting restarted listener")
	}
}
func TestResumeRetainsInterruptedGeneration(t *testing.T) {
	n, _ := testNode(t)
	id, e := n.beginIncoming("peer", "fixture", 10, 0)
	if e != nil {
		t.Fatal(e)
	}
	n.failIncoming(id, errors.New("network"))
	resumed, e := n.beginIncoming("peer", "fixture", 5, 5)
	if e != nil || resumed != id {
		t.Fatalf("resume generation: %q %q %v", id, resumed, e)
	}
}
