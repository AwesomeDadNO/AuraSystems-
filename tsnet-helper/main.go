package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"tailscale.com/tsnet"
)

type initConfig struct {
	StateDir   string `json:"state_dir"`
	Hostname   string `json:"hostname"`
	AuthKey    string `json:"auth_key,omitempty"`
	HTTPSPort  int    `json:"https_port"`
	TargetAddr string `json:"target_addr"`
}

type statusEvent struct {
	Running      bool   `json:"running"`
	Connected    bool   `json:"connected"`
	BackendState string `json:"backend_state"`
	Hostname     string `json:"hostname"`
	TailscaleIP  string `json:"tailscale_ip,omitempty"`
	MagicDNS     string `json:"magic_dns,omitempty"`
	TailscaleURL string `json:"tailscale_url,omitempty"`
	Error        string `json:"error,omitempty"`
}

var (
	hostnameChars = regexp.MustCompile(`[^a-z0-9-]+`)
	tsKeyRegex    = regexp.MustCompile(`tskey-[A-Za-z0-9_-]+`)
	outMu         sync.Mutex
)

func cleanHostname(name string) string {
	h := strings.Trim(hostnameChars.ReplaceAllString(strings.ToLower(name), "-"), "-")
	if len(h) > 63 {
		h = strings.Trim(h[:63], "-")
	}
	if h == "" {
		return "auraserver"
	}
	return h
}

func redactSecrets(text, authKey string) string {
	if text == "" {
		return ""
	}
	if authKey != "" {
		text = strings.ReplaceAll(text, authKey, "[redacted]")
	}
	text = tsKeyRegex.ReplaceAllString(text, "[redacted]")
	text = strings.Join(strings.Fields(text), " ")
	if len(text) > 500 {
		text = text[:500]
	}
	return text
}

func emitStatus(ev statusEvent) {
	outMu.Lock()
	defer outMu.Unlock()
	_ = json.NewEncoder(os.Stdout).Encode(ev)
}

func hasExistingTsnetIdentity(stateDir string) bool {
	stateFile := filepath.Join(stateDir, "tailscaled.state")
	data, err := os.ReadFile(stateFile)
	if err != nil {
		return false
	}
	s := string(data)
	return strings.Contains(s, "\"_current-profile\"") || strings.Contains(s, "\"_profiles\"")
}

func forwardTCPListener(ctx context.Context, ln net.Listener, targetAddr string) {
	slots := make(chan struct{}, 64)
	for {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		select {
		case slots <- struct{}{}:
		default:
			_ = conn.Close()
			continue
		}
		go func(client net.Conn) {
			defer func() { <-slots }()
			defer client.Close()

			dialCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
			upstream, err := (&net.Dialer{}).DialContext(dialCtx, "tcp", targetAddr)
			cancel()
			if err != nil {
				return
			}
			defer upstream.Close()

			stop := context.AfterFunc(ctx, func() {
				_ = client.Close()
				_ = upstream.Close()
			})
			defer stop()

			done := make(chan struct{}, 2)
			go func() {
				_, _ = io.Copy(upstream, client)
				done <- struct{}{}
			}()
			go func() {
				_, _ = io.Copy(client, upstream)
				done <- struct{}{}
			}()
			<-done
			_ = client.Close()
			_ = upstream.Close()
			<-done
		}(conn)
	}
}

func main() {
	dec := json.NewDecoder(os.Stdin)
	var cfg initConfig
	if err := dec.Decode(&cfg); err != nil {
		emitStatus(statusEvent{
			BackendState: "Error",
			Error:        "failed to read tsnet configuration from stdin",
		})
		os.Exit(1)
	}

	hostname := cleanHostname(cfg.Hostname)
	if cfg.HTTPSPort <= 0 || cfg.HTTPSPort > 65535 {
		cfg.HTTPSPort = 8443
	}
	if cfg.TargetAddr == "" {
		cfg.TargetAddr = fmt.Sprintf("127.0.0.1:%d", cfg.HTTPSPort)
	}
	if cfg.StateDir == "" {
		emitStatus(statusEvent{
			BackendState: "Error",
			Hostname:     hostname,
			Error:        "missing isolated tsnet state directory",
		})
		os.Exit(1)
	}
	if err := os.MkdirAll(cfg.StateDir, 0o700); err != nil {
		emitStatus(statusEvent{
			BackendState: "Error",
			Hostname:     hostname,
			Error:        "failed to create isolated tsnet state directory",
		})
		os.Exit(1)
	}

	if cfg.AuthKey == "" && !hasExistingTsnetIdentity(cfg.StateDir) {
		emitStatus(statusEvent{
			BackendState: "NeedsLogin",
			Hostname:     hostname,
			Error:        "no persisted tsnet node identity and no Auth Key provided",
		})
		os.Exit(1)
	}

	emitStatus(statusEvent{
		Running:      true,
		Connected:    false,
		BackendState: "Starting",
		Hostname:     hostname,
	})

	srv := &tsnet.Server{
		Hostname: hostname,
		Dir:      cfg.StateDir,
		AuthKey:  cfg.AuthKey,
		Ephemeral: false,
		Logf:     func(string, ...any) {}, // Never leak internal logs or keys to stdout/stderr
	}
	defer srv.Close()

	lifetimeCtx, cancelLifetime := context.WithCancel(context.Background())
	defer cancelLifetime()

	// Watch stdin closure (when AuraServer stops or disconnects the helper)
	go func() {
		_, _ = io.Copy(io.Discard, os.Stdin)
		cancelLifetime()
	}()

	upCtx, cancelUp := context.WithTimeout(lifetimeCtx, 45*time.Second)
	st, upErr := srv.Up(upCtx)
	cancelUp()
	if upErr != nil {
		bState := "Error"
		if lc, e := srv.LocalClient(); e == nil {
			pCtx, pCancel := context.WithTimeout(context.Background(), 2*time.Second)
			if cur, e := lc.Status(pCtx); e == nil && cur.BackendState != "" {
				bState = cur.BackendState
			}
			pCancel()
		}
		emitStatus(statusEvent{
			Running:      false,
			Connected:    false,
			BackendState: bState,
			Hostname:     hostname,
			Error:        redactSecrets(upErr.Error(), cfg.AuthKey),
		})
		os.Exit(1)
	}

	// Open pure userspace TCP forwarders inside tsnet for AuraServer's HTTPS port (and 443 if different).
	// Never enables Funnel, exit nodes, or subnet routing.
	primaryLn, err := srv.Listen("tcp", fmt.Sprintf(":%d", cfg.HTTPSPort))
	if err != nil {
		emitStatus(statusEvent{
			Running:      false,
			Connected:    false,
			BackendState: "Error",
			Hostname:     hostname,
			Error:        redactSecrets(err.Error(), cfg.AuthKey),
		})
		os.Exit(1)
	}
	defer primaryLn.Close()
	go forwardTCPListener(lifetimeCtx, primaryLn, cfg.TargetAddr)

	if cfg.HTTPSPort != 443 {
		if ln443, err443 := srv.Listen("tcp", ":443"); err443 == nil {
			defer ln443.Close()
			go forwardTCPListener(lifetimeCtx, ln443, cfg.TargetAddr)
		}
	}

	publishFromState := func(s *tsnet.Server) {
		lc, err := s.LocalClient()
		if err != nil {
			return
		}
		pCtx, pCancel := context.WithTimeout(lifetimeCtx, 3*time.Second)
		defer pCancel()
		cur, err := lc.Status(pCtx)
		if err != nil || cur == nil {
			return
		}
		var ipv4 string
		for _, ip := range cur.TailscaleIPs {
			if ip.Is4() {
				ipv4 = ip.String()
				break
			}
		}
		if ipv4 == "" && len(cur.TailscaleIPs) > 0 {
			ipv4 = cur.TailscaleIPs[0].String()
		}
		var magic string
		actualHost := hostname
		if cur.Self != nil {
			magic = strings.TrimSuffix(cur.Self.DNSName, ".")
			if cur.Self.HostName != "" {
				actualHost = cur.Self.HostName
			}
		}
		var tsURL string
		if magic != "" {
			tsURL = fmt.Sprintf("https://%s:%d", magic, cfg.HTTPSPort)
		} else if ipv4 != "" {
			tsURL = fmt.Sprintf("https://%s:%d", ipv4, cfg.HTTPSPort)
		}
		connected := cur.BackendState == "Running" && (ipv4 != "" || magic != "")
		emitStatus(statusEvent{
			Running:      true,
			Connected:    connected,
			BackendState: cur.BackendState,
			Hostname:     actualHost,
			TailscaleIP:  ipv4,
			MagicDNS:     magic,
			TailscaleURL: tsURL,
		})
	}

	_ = st
	publishFromState(srv)

	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-lifetimeCtx.Done():
			return
		case <-ticker.C:
			publishFromState(srv)
		}
	}
}
