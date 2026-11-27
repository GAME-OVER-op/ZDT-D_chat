package connectivity_test

import (
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"net"
	"net/url"
	"testing"
	"time"

	iwt "github.com/Arceliar/ironwood/types"
	"github.com/yggdrasil-network/yggdrasil-go/src/config"
	"github.com/yggdrasil-network/yggdrasil-go/src/core"
)

// Neither handset accepts inbound connections. Their bootstrap peers are different,
// and neither transit node runs a chat server. This exercises the production overlay,
// not a simulated NAT or a claim that two arbitrary provider networks can reach it.
func TestOutboundOnlyPhonesAcrossDifferentRelays(t *testing.T) {
	newNode := func() *core.Core {
		t.Helper()
		_, secret, err := ed25519.GenerateKey(rand.Reader)
		if err != nil {
			t.Fatal(err)
		}
		cfg := config.NodeConfig{PrivateKey: config.KeyBytes(secret)}
		if err := cfg.GenerateSelfSignedCertificate(); err != nil {
			t.Fatal(err)
		}
		node, err := core.New(cfg.Certificate, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(node.Stop)
		return node
	}
	listen := func(n *core.Core) *url.URL {
		t.Helper()
		l, err := n.Listen(&url.URL{Scheme: "tls", Host: net.JoinHostPort("127.0.0.1", "0")}, "")
		if err != nil {
			t.Fatal(err)
		}
		return &url.URL{Scheme: "tls", Host: l.Addr().String()}
	}
	left, right, alice, bob := newNode(), newNode(), newNode(), newNode()
	l, r := listen(left), listen(right)
	for _, edge := range []struct {
		from *core.Core
		to   *url.URL
	}{{left, r}, {alice, l}, {bob, r}} {
		if err := edge.from.AddPeer(edge.to, ""); err != nil {
			t.Fatal(err)
		}
	}
	type received struct {
		from net.Addr
		data []byte
		err  error
	}
	// Like the JNI bridge, read continuously at both ends: session acknowledgements
	// are handled inside ReadFrom even on a handset currently only sending traffic.
	reader := func(node *core.Core) <-chan received {
		ch := make(chan received, 8)
		go func() {
			defer close(ch)
			buf := make([]byte, 512)
			for {
				n, addr, err := node.ReadFrom(buf)
				select {
				case ch <- received{addr, bytes.Clone(buf[:n]), err}:
				case <-t.Context().Done():
					return
				}
				if err != nil {
					return
				}
			}
		}()
		return ch
	}
	atAlice, atBob := reader(alice), reader(bob)
	exchange := func(from, to *core.Core, incoming <-chan received, payload []byte) {
		t.Helper()
		deadline := time.NewTimer(15 * time.Second)
		defer deadline.Stop()
		retry := time.NewTicker(250 * time.Millisecond)
		defer retry.Stop()
		for {
			if _, err := from.WriteTo(payload, iwt.Addr(to.PublicKey())); err != nil {
				t.Fatal(err)
			}
			select {
			case msg := <-incoming:
				if msg.err != nil {
					t.Fatal(msg.err)
				}
				origin, ok := msg.from.(iwt.Addr)
				if !ok || !bytes.Equal(origin, from.PublicKey()) || !bytes.Equal(msg.data, payload) {
					t.Fatal("unexpected overlay datagram")
				}
				return
			case <-retry.C:
			case <-deadline.C:
				t.Fatal("no overlay delivery within deadline")
			}
		}
	}
	exchange(alice, bob, atBob, []byte("request"))
	exchange(bob, alice, atAlice, []byte("response"))
}
