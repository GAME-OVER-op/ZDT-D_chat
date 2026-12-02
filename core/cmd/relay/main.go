// Package main implements a small MQTT 3.1.1 relay for opaque, signed chat frames.
// It has no third-party dependencies and keeps no message history.
package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"flag"
	"io"
	"log"
	"net"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"
)

const (
	defaultMaxPacket = 256 * 1024
	defaultRate      = 50
	maxRemaining     = 268435455 // MQTT remaining-length field limit
	writeTimeout     = 5 * time.Second
	outboxCapacity   = 64
)

type options struct {
	addr      string
	certFile  string
	keyFile   string
	maxPacket int
	rate      int // published frames per second per client; 0 disables the limit
}

type broker struct {
	opts      options
	listener  net.Listener
	done      chan struct{}
	closeOnce sync.Once
	mu        sync.RWMutex
	clients   map[*client]struct{}
	wg        sync.WaitGroup
}

func newBroker(opts options) *broker {
	if opts.maxPacket <= 0 {
		opts.maxPacket = defaultMaxPacket
	}
	if opts.rate < 0 {
		opts.rate = 0
	}
	return &broker{
		opts:    opts,
		done:    make(chan struct{}),
		clients: make(map[*client]struct{}),
	}
}

func (b *broker) listen() (net.Listener, error) {
	ln, err := net.Listen("tcp", b.opts.addr)
	if err != nil {
		return nil, err
	}
	if b.opts.certFile == "" && b.opts.keyFile == "" {
		return ln, nil
	}
	if b.opts.certFile == "" || b.opts.keyFile == "" {
		_ = ln.Close()
		return nil, errors.New("both -cert and -key are required")
	}
	cert, err := tls.LoadX509KeyPair(b.opts.certFile, b.opts.keyFile)
	if err != nil {
		_ = ln.Close()
		return nil, err
	}
	return tls.NewListener(ln, &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{cert},
	}), nil
}

func (b *broker) start(ln net.Listener) <-chan error {
	b.listener = ln
	serveErr := make(chan error, 1)
	b.wg.Add(1)
	go func() {
		defer b.wg.Done()
		serveErr <- b.serve(ln)
	}()
	return serveErr
}

func (b *broker) serve(ln net.Listener) error {
	for {
		conn, err := ln.Accept()
		if err != nil {
			select {
			case <-b.done:
				return nil
			default:
				return err
			}
		}
		select {
		case <-b.done:
			_ = conn.Close()
			continue
		default:
		}
		c := newClient(b, conn)
		b.mu.Lock()
		b.clients[c] = struct{}{}
		b.mu.Unlock()
		b.wg.Add(1)
		go func() {
			defer b.wg.Done()
			c.run()
		}()
	}
}

func (b *broker) close() {
	b.closeOnce.Do(func() {
		close(b.done)
		if b.listener != nil {
			_ = b.listener.Close()
		}
		b.mu.RLock()
		all := make([]*client, 0, len(b.clients))
		for c := range b.clients {
			all = append(all, c)
		}
		b.mu.RUnlock()
		for _, c := range all {
			c.close()
		}
		b.wg.Wait()
	})
}

func (b *broker) fanout(from *client, topic string, payload []byte) {
	msg := encodePublish(topic, payload)
	b.mu.RLock()
	targets := make([]*client, 0, len(b.clients))
	for c := range b.clients {
		targets = append(targets, c)
	}
	b.mu.RUnlock()
	for _, c := range targets {
		if c == from || !c.matches(topic) {
			continue
		}
		c.send(msg)
	}
}

type client struct {
	b         *broker
	conn      net.Conn
	out       chan []byte
	filters   map[string]struct{}
	filtersMu sync.RWMutex
	limiter   windowLimiter
	connected bool
	done      chan struct{}
	closeOnce sync.Once
}

func newClient(b *broker, conn net.Conn) *client {
	return &client{
		b:       b,
		conn:    conn,
		out:     make(chan []byte, outboxCapacity),
		filters: make(map[string]struct{}),
		done:    make(chan struct{}),
	}
}

func (c *client) close() {
	c.closeOnce.Do(func() {
		close(c.done)
		_ = c.conn.Close()
	})
}

func (c *client) send(msg []byte) {
	select {
	case <-c.done:
		return
	default:
	}
	// A slow subscriber must not block the publisher or the whole relay.
	select {
	case c.out <- msg:
	default:
	}
}

func (c *client) run() {
	c.b.wg.Add(1)
	go func() {
		defer c.b.wg.Done()
		c.writeLoop()
	}()
	c.readLoop()
	c.close()
	c.b.mu.Lock()
	delete(c.b.clients, c)
	c.b.mu.Unlock()
}

func (c *client) writeLoop() {
	for {
		select {
		case <-c.done:
			return
		case msg := <-c.out:
			_ = c.conn.SetWriteDeadline(time.Now().Add(writeTimeout))
			if _, err := c.conn.Write(msg); err != nil {
				c.close()
				return
			}
		}
	}
}

func (c *client) readLoop() {
	r := bufio.NewReader(c.conn)
	for {
		packet, err := readPacket(r, c.b.opts.maxPacket)
		if err != nil {
			return
		}
		if !c.handle(packet) {
			return
		}
	}
}

// handle returns false when the connection must be closed.
func (c *client) handle(p mqttPacket) bool {
	switch p.kind {
	case 1: // CONNECT
		if c.connected || !decodeConnect(p.body) {
			return false
		}
		c.connected = true
		c.send(encodeConnack())
	case 8: // SUBSCRIBE
		if !c.connected {
			return false
		}
		pid, topics, ok := decodeSubscribe(p.body)
		if !ok {
			return false
		}
		c.filtersMu.Lock()
		for _, topic := range topics {
			c.filters[topic] = struct{}{}
		}
		c.filtersMu.Unlock()
		c.send(encodeSuback(pid, len(topics)))
	case 3: // PUBLISH, QoS 0 only
		if !c.connected || p.flags&0x06 != 0 {
			return false
		}
		if !c.limiter.allow(time.Now(), c.b.opts.rate) {
			return true
		}
		topic, payload, ok := decodePublish(p.body)
		if !ok {
			return false
		}
		c.b.fanout(c, topic, payload)
	case 12: // PINGREQ
		if !c.connected {
			return false
		}
		c.send([]byte{0xd0, 0x00}) // PINGRESP
	case 14: // DISCONNECT
		return false
	}
	return true
}

func (c *client) matches(topic string) bool {
	c.filtersMu.RLock()
	defer c.filtersMu.RUnlock()
	for filter := range c.filters {
		if topicMatches(filter, topic) {
			return true
		}
	}
	return false
}

// windowLimiter is a simple fixed-window counter, sufficient for frame-level spam control.
type windowLimiter struct {
	mu      sync.Mutex
	window  time.Time
	allowed int
}

func (l *windowLimiter) allow(now time.Time, limit int) bool {
	if limit <= 0 {
		return true
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.window.IsZero() || now.Sub(l.window) >= time.Second {
		l.window = now
		l.allowed = 0
	}
	if l.allowed >= limit {
		return false
	}
	l.allowed++
	return true
}

func topicMatches(filter, topic string) bool {
	levels := strings.Split(filter, "/")
	names := strings.Split(topic, "/")
	for i, level := range levels {
		if level == "#" {
			return i == len(levels)-1
		}
		if i >= len(names) {
			return false
		}
		if level == "+" {
			continue
		}
		if level != names[i] {
			return false
		}
	}
	return len(levels) == len(names)
}

type mqttPacket struct {
	kind  byte
	flags byte
	body  []byte
}

func readPacket(r *bufio.Reader, max int) (mqttPacket, error) {
	first, err := r.ReadByte()
	if err != nil {
		return mqttPacket{}, err
	}
	remaining := 0
	multiplier := 1
	for {
		digit, err := r.ReadByte()
		if err != nil {
			return mqttPacket{}, err
		}
		remaining += int(digit&0x7f) * multiplier
		if digit&0x80 == 0 {
			break
		}
		multiplier *= 128
		if multiplier > 128*128*128 {
			return mqttPacket{}, errors.New("invalid remaining length")
		}
	}
	if remaining < 0 || remaining > max || remaining > maxRemaining {
		return mqttPacket{}, errors.New("packet too large")
	}
	body := make([]byte, remaining)
	if _, err := io.ReadFull(r, body); err != nil {
		return mqttPacket{}, err
	}
	return mqttPacket{kind: first >> 4, flags: first & 0x0f, body: body}, nil
}

type decoder struct {
	data []byte
	off  int
}

func (d *decoder) remaining() int { return len(d.data) - d.off }

func (d *decoder) take(n int) ([]byte, bool) {
	if n < 0 || n > d.remaining() {
		return nil, false
	}
	part := d.data[d.off : d.off+n]
	d.off += n
	return part, true
}

func (d *decoder) u8() (byte, bool) {
	part, ok := d.take(1)
	if !ok {
		return 0, false
	}
	return part[0], true
}

func (d *decoder) u16() (uint16, bool) {
	part, ok := d.take(2)
	if !ok {
		return 0, false
	}
	return uint16(part[0])<<8 | uint16(part[1]), true
}

func (d *decoder) text() (string, bool) {
	lenBytes, ok := d.take(2)
	if !ok {
		return "", false
	}
	n := int(lenBytes[0])<<8 | int(lenBytes[1])
	raw, ok := d.take(n)
	if !ok || !utf8.Valid(raw) {
		return "", false
	}
	return string(raw), true
}

func decodeConnect(body []byte) bool {
	d := decoder{data: body}
	name, ok := d.text()
	if !ok || name != "MQTT" {
		return false
	}
	level, ok := d.u8()
	if !ok || level != 4 {
		return false
	}
	if _, ok = d.u8(); !ok { // connect flags
		return false
	}
	if _, ok = d.take(2); !ok { // keep alive
		return false
	}
	_, ok = d.text() // client id
	return ok
}

func decodeSubscribe(body []byte) (uint16, []string, bool) {
	d := decoder{data: body}
	pid, ok := d.u16()
	if !ok {
		return 0, nil, false
	}
	var topics []string
	for d.remaining() > 0 {
		topic, ok := d.text()
		if !ok || topic == "" {
			return 0, nil, false
		}
		qos, ok := d.u8()
		if !ok || qos > 2 {
			return 0, nil, false
		}
		topics = append(topics, topic)
	}
	if len(topics) == 0 {
		return 0, nil, false
	}
	return pid, topics, true
}

func decodePublish(body []byte) (string, []byte, bool) {
	d := decoder{data: body}
	topic, ok := d.text()
	if !ok || topic == "" {
		return "", nil, false
	}
	return topic, d.data[d.off:], true
}

func encodeLength(n int) []byte {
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

func encodeString(s string) []byte {
	out := make([]byte, 2+len(s))
	out[0] = byte(len(s) >> 8)
	out[1] = byte(len(s))
	copy(out[2:], s)
	return out
}

func withHeader(kind byte, body []byte) []byte {
	out := []byte{kind << 4}
	out = append(out, encodeLength(len(body))...)
	return append(out, body...)
}

func encodeConnack() []byte { return []byte{0x20, 0x02, 0x00, 0x00} }

func encodeSuback(pid uint16, count int) []byte {
	body := make([]byte, 0, 2+count)
	body = append(body, byte(pid>>8), byte(pid))
	for i := 0; i < count; i++ {
		body = append(body, 0x00) // granted QoS 0
	}
	return withHeader(9, body)
}

func encodePublish(topic string, payload []byte) []byte {
	body := append(encodeString(topic), payload...)
	return withHeader(3, body)
}

func main() {
	var opts options
	flag.StringVar(&opts.addr, "addr", ":1883", "TCP listen address")
	flag.StringVar(&opts.certFile, "cert", "", "optional TLS certificate (PEM)")
	flag.StringVar(&opts.keyFile, "key", "", "optional TLS private key (PEM)")
	flag.IntVar(&opts.maxPacket, "max-packet", defaultMaxPacket, "maximum MQTT packet size in bytes")
	flag.IntVar(&opts.rate, "rate", defaultRate, "published frames per second per client (0 = unlimited)")
	flag.Parse()
	if opts.maxPacket <= 0 {
		log.Fatal("max-packet must be positive")
	}
	if opts.rate < 0 {
		log.Fatal("rate must be non-negative")
	}

	b := newBroker(opts)
	ln, err := b.listen()
	if err != nil {
		log.Fatalf("relay listen failed: %v", err)
	}
	serveErr := b.start(ln)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	select {
	case err := <-serveErr:
		if err != nil {
			log.Printf("relay stopped: %v", err)
		}
	case <-ctx.Done():
		log.Print("relay shutdown requested")
	}
	b.close()
}
