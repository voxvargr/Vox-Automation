package voxbridge

import (
	"context"
	"errors"
	"expvar"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"io"
	"os"
	"strconv"
	"sync/atomic"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
)

// The HTTP body reader cannot wait for JNI, SQLite, Keystore or peer status.
type progressReader struct {
	r     io.Reader
	bytes atomic.Int64
}

func (p *progressReader) Read(b []byte) (int, error) {
	n, e := p.r.Read(b)
	p.bytes.Add(int64(n))
	return n, e
}

func transferPath(st *ipnstate.Status, target string) string {
	if st != nil {
		for _, p := range st.Peer {
			if p == nil || p.ID != stableNodeID(target) {
				continue
			}
			switch {
			case p.PeerRelay != "":
				return "peer-relay"
			case p.CurAddr != "":
				return "direct"
			// Idle peers advertise a home DERP even when no traffic is relayed.
			case p.Active && p.Relay != "":
				return "relay"
			}
		}
	}
	return "unknown"
}

// These counters are local to this embedded node, shared with other Vox sockets.
// Hold the lazy metric, never a process-wide counter or a dump of peer data.
func tcpRetransmits(s *tsnet.Server) expvar.Var {
	if s == nil || s.Sys() == nil {
		return nil
	}
	ns, ok := s.Sys().Netstack.GetOK()
	if !ok {
		return nil
	}
	provider, ok := ns.(interface{ ExpVar() expvar.Var })
	if !ok {
		return nil
	}
	set, ok := provider.ExpVar().(interface{ Get(string) expvar.Var })
	if !ok {
		return nil
	}
	return set.Get("counter_tcp_retransmits")
}
func counterValue(v expvar.Var) int64 {
	if v != nil {
		value, e := strconv.ParseInt(v.String(), 10, 64)
		if e == nil && value >= 0 {
			return value
		}
	}
	return -1
}

type sendStats struct {
	target   string
	client   *local.Client
	started  time.Time
	last     time.Time
	previous int64
	retries  expvar.Var
	initial  int64
	path     string
}

func newSendStats(s *tsnet.Server, lc *local.Client, target string) *sendStats {
	v := tcpRetransmits(s)
	now := time.Now()
	return &sendStats{target: target, client: lc, started: now, last: now, initial: counterValue(v), retries: v, path: "unknown"}
}

func (m *sendStats) sample(ctx context.Context, now time.Time, sent int64, final bool) map[string]any {
	out := map[string]any{"bytes": sent, "sendMs": now.Sub(m.started).Milliseconds()}
	if final {
		m.last = m.started
		m.previous = 0
	}
	if elapsed := now.Sub(m.last); elapsed > 0 && sent >= m.previous {
		out["bytesPerSecond"] = int64(float64(sent-m.previous) / elapsed.Seconds())
	}
	m.last, m.previous = now, sent
	if current := counterValue(m.retries); m.initial >= 0 && current >= m.initial {
		out["tcpRetransmits"] = current - m.initial
	}
	if m.client != nil && ctx.Err() == nil {
		probe, cancel := context.WithTimeout(ctx, 200*time.Millisecond)
		status, err := m.client.Status(probe)
		cancel()
		if err == nil {
			if path := transferPath(status, m.target); path != "unknown" || !final {
				m.path = path
			}
		} else if !final && ctx.Err() == nil {
			m.path = "unknown"
		}
	}
	out["path"] = m.path
	return out
}

// One sampler for this send. Join it before reporting the terminal outcome so a
// previous attempt can never post progress after a retry starts.
func (m *sendStats) monitor(ctx context.Context, reader *progressReader, emit func(map[string]any)) func() {
	ctx, stop := context.WithCancel(ctx)
	done := make(chan struct{})
	go func() {
		defer close(done)
		tick := time.NewTicker(750 * time.Millisecond)
		defer tick.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-tick.C:
				event := m.sample(ctx, time.Now(), reader.bytes.Load(), false)
				if ctx.Err() == nil {
					emit(event)
				}
			}
		}
	}()
	return func() { stop(); <-done }
}

// gVisor takes this option from the node when SACK is negotiated. Only the
// explicit trial may change it. It is never process-global. Other new TCP
// connections established during this window can retain their negotiated mode.
// The pinned tsnet default is zero. Refuse to replace an explicit environment
// override. No other Vox component sets the option.
func (n *Node) beginSendMode(s *tsnet.Server, trial bool) (func(), error) {
	busy := errors.New("another transfer is using a different recovery mode")
	if !trial {
		if !n.sendMode.TryRLock() {
			return nil, busy
		}
		return n.sendMode.RUnlock, nil
	}
	if !n.sendMode.TryLock() {
		return nil, busy
	}
	release := n.sendMode.Unlock
	_, overridden := os.LookupEnv("TS_NETSTACK_ENABLE_RACK")
	if overridden || s == nil || s.Sys() == nil {
		release()
		return nil, errors.New("recovery trial unavailable")
	}
	ns, _ := s.Sys().Netstack.GetOK()
	dialer, ok := s.Sys().Dialer.GetOK()
	setter, canSet := ns.(interface {
		SetTransportProtocolOption(tcpip.TransportProtocolNumber, tcpip.SettableTransportProtocolOption) tcpip.Error
	})
	if !ok || dialer == nil || !canSet {
		release()
		return nil, errors.New("recovery trial unavailable")
	}
	transport := dialer.PeerAPITransport()
	mode := tcpip.TCPRecovery(tcpip.TCPRACKLossDetection)
	if setter.SetTransportProtocolOption(tcp.ProtocolNumber, &mode) != nil {
		release()
		return nil, errors.New("recovery trial unavailable")
	}
	transport.CloseIdleConnections()
	return func() {
		defer release()
		standard := tcpip.TCPRecovery(0)
		// Same validated option type, applied to the same pinned stack.
		setter.SetTransportProtocolOption(tcp.ProtocolNumber, &standard)
		transport.CloseIdleConnections()
	}, nil
}
