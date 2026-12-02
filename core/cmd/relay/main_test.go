package main

import (
	"bufio"
	"io"
	"net"
	"testing"
	"time"
)

type wirePacket struct {
	kind byte
	body []byte
}

type testRelay struct {
	addr     string
	serveErr <-chan error
	broker   *broker
}

func startRelay(t *testing.T, maxPacket, rate int) *testRelay {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	b := newBroker(options{addr: ln.Addr().String(), maxPacket: maxPacket, rate: rate})
	serveErr := b.start(ln)
	relay := &testRelay{addr: ln.Addr().String(), serveErr: serveErr, broker: b}
	t.Cleanup(func() { b.close() })
	return relay
}

type testClient struct {
	t    *testing.T
	conn net.Conn
	r    *bufio.Reader
}

func dialClient(t *testing.T, addr string) *testClient {
	t.Helper()
	conn, err := net.DialTimeout("tcp", addr, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	c := &testClient{t: t, conn: conn, r: bufio.NewReader(conn)}
	t.Cleanup(func() { _ = conn.Close() })
	c.write(testConnect("test-client"))
	p := c.read(2 * time.Second)
	if p.kind != 2 || len(p.body) != 2 || p.body[1] != 0 {
		t.Fatalf("expected successful CONNACK, got kind=%d body=%v", p.kind, p.body)
	}
	return c
}

func (c *testClient) write(frame []byte) {
	c.t.Helper()
	_ = c.conn.SetWriteDeadline(time.Now().Add(2 * time.Second))
	if _, err := c.conn.Write(frame); err != nil {
		c.t.Fatal(err)
	}
}

func (c *testClient) read(timeout time.Duration) wirePacket {
	c.t.Helper()
	_ = c.conn.SetReadDeadline(time.Now().Add(timeout))
	p, err := readWirePacket(c.r)
	if err != nil {
		c.t.Fatal(err)
	}
	_ = c.conn.SetReadDeadline(time.Time{})
	return p
}

func (c *testClient) expectSilence(timeout time.Duration) {
	c.t.Helper()
	_ = c.conn.SetReadDeadline(time.Now().Add(timeout))
	_, err := readWirePacket(c.r)
	_ = c.conn.SetReadDeadline(time.Time{})
	if err == nil {
		c.t.Fatal("unexpected packet")
	}
	if nerr, ok := err.(net.Error); !ok || !nerr.Timeout() {
		c.t.Fatalf("unexpected read error: %v", err)
	}
}

func (c *testClient) expectSuback(pid uint16) {
	c.t.Helper()
	p := c.read(2 * time.Second)
	if p.kind != 9 || len(p.body) < 3 {
		c.t.Fatalf("expected SUBACK, got kind=%d body=%v", p.kind, p.body)
	}
	if got := uint16(p.body[0])<<8 | uint16(p.body[1]); got != pid {
		c.t.Fatalf("SUBACK packet id = %d, want %d", got, pid)
	}
	for _, code := range p.body[2:] {
		if code != 0 {
			c.t.Fatalf("subscription rejected with code %d", code)
		}
	}
}

func TestFanoutAndTopicFiltering(t *testing.T) {
	relay := startRelay(t, 64*1024, 0)
	const topic = "zdtd/chat/v1/room"
	first := dialClient(t, relay.addr)
	second := dialClient(t, relay.addr)
	unrelated := dialClient(t, relay.addr)
	first.write(testSubscribe(1, topic))
	first.expectSuback(1)
	second.write(testSubscribe(2, topic))
	second.expectSuback(2)
	unrelated.write(testSubscribe(3, "zdtd/other"))
	unrelated.expectSuback(3)

	publisher := dialClient(t, relay.addr)
	publisher.write(testPublish(topic, []byte("opaque-signed-frame")))
	for _, c := range []*testClient{first, second} {
		p := c.read(2 * time.Second)
		if p.kind != 3 {
			t.Fatalf("expected PUBLISH, got kind %d", p.kind)
		}
		gotTopic, payload, ok := splitPublish(p.body)
		if !ok || gotTopic != topic || string(payload) != "opaque-signed-frame" {
			t.Fatalf("bad PUBLISH payload: topic=%q payload=%q ok=%v", gotTopic, payload, ok)
		}
	}
	unrelated.expectSilence(200 * time.Millisecond)
}

func TestPublisherDoesNotReceiveOwnPublish(t *testing.T) {
	relay := startRelay(t, 64*1024, 0)
	const topic = "zdtd/chat/v1/room"
	self := dialClient(t, relay.addr)
	peer := dialClient(t, relay.addr)
	self.write(testSubscribe(1, topic))
	self.expectSuback(1)
	peer.write(testSubscribe(2, topic))
	peer.expectSuback(2)

	self.write(testPublish(topic, []byte("from-self")))
	if p := peer.read(2 * time.Second); p.kind != 3 {
		t.Fatalf("peer expected PUBLISH, got kind %d", p.kind)
	}
	self.expectSilence(200 * time.Millisecond)
}

func TestWildcardSubscription(t *testing.T) {
	relay := startRelay(t, 64*1024, 0)
	subscriber := dialClient(t, relay.addr)
	subscriber.write(testSubscribe(1, "zdtd/#"))
	subscriber.expectSuback(1)
	publisher := dialClient(t, relay.addr)
	publisher.write(testPublish("zdtd/chat/v1/room", []byte("wildcard")))
	if p := subscriber.read(2 * time.Second); p.kind != 3 {
		t.Fatalf("expected PUBLISH via wildcard, got kind %d", p.kind)
	}
}

func TestPingResp(t *testing.T) {
	relay := startRelay(t, 64*1024, 0)
	c := dialClient(t, relay.addr)
	c.write([]byte{0xc0, 0x00})
	p := c.read(2 * time.Second)
	if p.kind != 13 || len(p.body) != 0 {
		t.Fatalf("expected empty PINGRESP, got kind=%d body=%v", p.kind, p.body)
	}
}

func TestOversizedPacketRejected(t *testing.T) {
	relay := startRelay(t, 128, 0)
	c := dialClient(t, relay.addr)
	c.write(testPublish("topic", make([]byte, 300)))
	_ = c.conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := readWirePacket(c.r); err == nil {
		t.Fatal("relay accepted an oversized packet")
	} else if nerr, ok := err.(net.Error); ok && nerr.Timeout() {
		t.Fatal("relay did not close the connection after an oversized packet")
	}
}

func TestRateLimitDropsExcessFrames(t *testing.T) {
	relay := startRelay(t, 64*1024, 2)
	const topic = "zdtd/rate"
	subscriber := dialClient(t, relay.addr)
	subscriber.write(testSubscribe(1, topic))
	subscriber.expectSuback(1)
	publisher := dialClient(t, relay.addr)
	for i := 0; i < 5; i++ {
		publisher.write(testPublish(topic, []byte{byte(i)}))
	}
	for i := 0; i < 2; i++ {
		if p := subscriber.read(2 * time.Second); p.kind != 3 {
			t.Fatalf("expected allowed PUBLISH, got kind %d", p.kind)
		}
	}
	subscriber.expectSilence(200 * time.Millisecond)
}

func TestShutdownClosesClients(t *testing.T) {
	relay := startRelay(t, 64*1024, 0)
	c := dialClient(t, relay.addr)
	relay.broker.close()
	_ = c.conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := readWirePacket(c.r); err == nil {
		t.Fatal("client connection survived shutdown")
	}
	select {
	case err := <-relay.serveErr:
		if err != nil {
			t.Fatalf("serve returned error after shutdown: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("serve did not stop after shutdown")
	}
}

// Independent wire helpers for the test-side MQTT client.

func testLength(n int) []byte {
	var out []byte
	for {
		digit := byte(n & 0x7f)
		n >>= 7
		if n > 0 {
			digit |= 0x80
		}
		out = append(out, digit)
		if n == 0 {
			return out
		}
	}
}

func testFrame(kind byte, body []byte) []byte {
	out := []byte{kind << 4}
	out = append(out, testLength(len(body))...)
	return append(out, body...)
}

func testString(s string) []byte {
	out := make([]byte, 2+len(s))
	out[0] = byte(len(s) >> 8)
	out[1] = byte(len(s))
	copy(out[2:], s)
	return out
}

func testConnect(id string) []byte {
	body := []byte{0x00, 0x04, 'M', 'Q', 'T', 'T', 0x04, 0x02, 0x00, 0x3c}
	body = append(body, testString(id)...)
	return testFrame(1, body)
}

func testSubscribe(pid uint16, topics ...string) []byte {
	body := []byte{byte(pid >> 8), byte(pid)}
	for _, topic := range topics {
		body = append(body, testString(topic)...)
		body = append(body, 0x00)
	}
	return testFrame(8, body)
}

func testPublish(topic string, payload []byte) []byte {
	body := append(testString(topic), payload...)
	return testFrame(3, body)
}

func splitPublish(body []byte) (string, []byte, bool) {
	if len(body) < 2 {
		return "", nil, false
	}
	n := int(body[0])<<8 | int(body[1])
	if n > len(body)-2 {
		return "", nil, false
	}
	return string(body[2 : 2+n]), body[2+n:], true
}

func readWirePacket(r *bufio.Reader) (wirePacket, error) {
	first, err := r.ReadByte()
	if err != nil {
		return wirePacket{}, err
	}
	remaining := 0
	multiplier := 1
	for i := 0; i < 4; i++ {
		digit, err := r.ReadByte()
		if err != nil {
			return wirePacket{}, err
		}
		remaining += int(digit&0x7f) * multiplier
		if digit&0x80 == 0 {
			break
		}
		multiplier *= 128
	}
	body := make([]byte, remaining)
	if _, err := io.ReadFull(r, body); err != nil {
		return wirePacket{}, err
	}
	return wirePacket{kind: first >> 4, body: body}, nil
}
