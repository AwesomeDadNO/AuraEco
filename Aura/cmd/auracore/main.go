// auracore is the master Ecosystem Hub & Backend server for Aura.
package main

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"errors"
	"flag"
	"fmt"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/tlscert"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/backup"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/matter"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/web"
)

var version = "1.0.7-alpha"

func main() {
	action := run()
	if action != "restart" {
		return
	}
	if os.Getenv("AURACORE_SUPERVISED") == "1" {
		os.Exit(75)
	}
	if err := restartSelf(); err != nil {
		log.Printf("AuraCore restart failed: %v", err)
		os.Exit(1)
	}
}

func run() string {
	defaultCfg, _ := config.DefaultPath()
	addr := flag.String("addr", ":8989", "address to listen on (default :8989)")
	tlsAddr := flag.String("tls-addr", "", "address for HTTPS on the home network (default: the HTTP port + 1, \"off\" to turn it off)")
	cfgPath := flag.String("config", defaultCfg, "path to config file")
	discoveryPort := flag.Int("discovery-port", network.DiscoveryPort, "UDP port for AuraConnect discovery (default 47132, 0=off)")
	openFlag := flag.String("open", "auto", "open admin page in browser: auto, always, or never")
	showVersion := flag.Bool("version", false, "print version and exit")
	guardPairAddr := flag.String("auraguard-pair-addr", "auto", "AuraGuard QR pairing on an explicit private address")
	guardHTTPSAddr := flag.String("auraguard-https-addr", "auto", "AuraGuard device HTTPS on an explicit private address")
	auraGuardDir := flag.String("auraguard-dir", "", "enable the loopback AuraGuard pilot with this private credential directory")
	auraGuardAddr := flag.String("auraguard-addr", "127.0.0.1:19445", "loopback AuraGuard pilot address")
	jarvisHome := flag.String("jarvis-home", jarvis.DefaultHome(), "directory containing the local Jarvis module")
	jarvisModelEndpoint := flag.String("jarvis-model-endpoint", "http://127.0.0.1:11434", "literal loopback URL of the local Jarvis model server")
	jarvisModel := flag.String("jarvis-model", "llama3.2", "installed local model name used by Jarvis")
	jarvisSource := flag.String("jarvis-source", ".", "local AuraCore checkout for Jarvis code review")
	flag.Parse()

	if *showVersion {
		fmt.Println("AuraCore", version)
		return ""
	}
	if *cfgPath == "" {
		fatal("Missing config path; specify -config <file>.")
	}

	closeLog := setupLog(filepath.Dir(*cfgPath))
	defer closeLog()
	log.Printf("AuraCore Master Hub %s", version)

	// A restore chosen on the admin page is put in place now, before anything opens the files.
	if applied, err := backup.ApplyPending(filepath.Dir(*cfgPath)); err != nil {
		log.Printf("Restore failed: %v", err)
	} else if applied {
		log.Printf("Restore: the backup is in place (the old files are in before-restore-…)")
	}

	// AuraGuard first: its key decrypts the secrets in the settings.
	g, err := guard.Open(filepath.Dir(*cfgPath))
	if err != nil {
		fatal("AuraGuard could not start: %v", err)
	}
	store, err := config.OpenSealed(*cfgPath, g.Vault())
	if err != nil {
		fatal("Could not read the settings: %v", err)
	}

	dbPath := filepath.Join(filepath.Dir(store.Path()), "auracore.db")
	db, err := database.Open(dbPath)
	if err != nil {
		fatal("Could not open the database: %v", err)
	}
	defer db.Close()

	ln, err := net.Listen("tcp", *addr)
	if err != nil {
		if url, ok := runningCore(*addr); ok {
			log.Printf("AuraCore is already running: %s", url)
			openBrowser(url, *openFlag)
			return ""
		}
		fatal("Cannot use %s: %v", *addr, err)
	}
	port := ln.Addr().(*net.TCPAddr).Port

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	srv := web.New(store, db, g)
	jarvisData := filepath.Join(filepath.Dir(store.Path()), "jarvis")
	agent, err := jarvis.OpenAgent(jarvisData, *jarvisSource, *jarvisModelEndpoint, *jarvisModel)
	if err != nil {
		log.Printf("Jarvis assistant unavailable: %v", err)
	} else {
		srv.AttachJarvisAgent(agent)
		defer agent.Close()
	}
	sentinel := jarvis.New(*jarvisHome, jarvisData, g.Vault())
	srv.AttachJarvis(sentinel)
	defer sentinel.Close()
	if err := sentinel.Start(ctx); err != nil {
		log.Printf("Jarvis not active: %v", err)
	} else {
		log.Printf("Jarvis follows AuraGuard in DRY_RUN mode")
	}

	// Matter controller helper (matter.js on the bundled Node); runs only while Matter is turned on.
	matterHelper := matter.New(log.Printf)
	srv.SetMatter(matterHelper)
	defer matterHelper.Stop()
	// Matter bridge (AuraCore's devices in Google Home and Apple Home); runs only while it is turned on.
	bridgeHelper := matter.NewBridge(log.Printf)
	srv.SetBridge(bridgeHelper)
	defer bridgeHelper.Stop()
	srv.Port = port
	srv.Version = version
	srv.OnShutdown = stop
	serverAction := make(chan string, 1)
	srv.OnServerAction = func(action string) {
		select {
		case serverAction <- action:
		default:
		}
	}
	ensureIdentity(store)

	// Initialize unified AuraConnect hub & SQLite snapshot store (single protocol for all Aura apps)
	acDBPath := filepath.Join(filepath.Dir(store.Path()), "auraconnect.db")
	acStore, err := auraconnect.Open(acDBPath)
	if err != nil {
		log.Printf("AuraConnect could not start: %v", err)
	} else {
		srv.AuraConnect = auraconnect.NewHub(acStore)
		defer acStore.Close()
		log.Printf("AuraConnect hub on (%s)", acDBPath)
	}

	guardEnabled := store.Get().Security.UsesAuraGuard()
	if !guardEnabled {
		*guardHTTPSAddr = "off"
	}
	if *guardHTTPSAddr == "auto" || *guardPairAddr == "auto" {
		addrs, _ := net.InterfaceAddrs()
		names := make([]string, 0, len(addrs))
		for _, addr := range addrs {
			names = append(names, addr.String())
		}
		host := network.GuardPrivateHost(names)
		if *guardHTTPSAddr == "auto" {
			*guardHTTPSAddr = net.JoinHostPort(host, "9443")
		}
		if *guardPairAddr == "auto" {
			*guardPairAddr = net.JoinHostPort(host, "9444")
		}
	}
	if *guardHTTPSAddr == "off" {
		*guardHTTPSAddr = ""
		*guardPairAddr = ""
	}
	if *guardPairAddr == "off" {
		*guardPairAddr = ""
	}
	if guardEnabled && *auraGuardDir != "" && *guardHTTPSAddr == "" {
		if srv.AuraConnect == nil {
			fatal("AuraGuard pilot requires AuraConnect.")
		}
		bound, err := liveguard.Start(ctx, *auraGuardAddr, *auraGuardDir, srv.GuardedAuraConnectHello)
		if err != nil {
			fatal("AuraGuard pilot could not start: %v", err)
		}
		log.Printf("AuraGuard pilot on %s", bound)
	}

	// Initialize embedded AMC module if enabled
	if store.Get().AMC.Enabled {
		amcSvc := amc.New(store, filepath.Dir(store.Path()), version)
		amcSvc.Port = port
		amcSvc.Active = srv.MediaOn // the library is only scanned while AuraMediaEngine is on
		if err := amcSvc.Start(ctx); err != nil {
			log.Printf("AMC could not start: %v", err)
		} else {
			srv.AMC = amcSvc
			defer amcSvc.Close()
			log.Printf("AMC module on (music: %s)", store.Get().EffectiveMusicDir())
		}
	}

	tsNode := network.NewTailscaleNode(store.Get().Tailscale, filepath.Dir(store.Path()))
	srv.TailscaleNode = tsNode
	hostTailnet := network.WatchHostTailnet(ctx, ln.Addr().(*net.TCPAddr))
	tailnetAddress := func() string {
		if address := tsNode.Address(); address != "" {
			return address
		}
		return hostTailnet()
	}
	srv.TailnetAdvertisement = tailnetAddress
	if agent != nil {
		agent.SetTailscaleStatusProvider(func() jarvis.TailscaleStatus {
			status := tsNode.Status()
			return jarvis.TailscaleStatus{Available: true, Running: status.Running, Hostname: status.Hostname, IP: status.IP, Error: status.Error}
		})
	}
	defer tsNode.Stop()

	if *discoveryPort > 0 {
		d, err := network.ListenDiscovery(*discoveryPort, func() (string, string, int) {
			c := store.Get()
			return c.ServerID, c.ServerName, port
		}, tailnetAddress)
		if err != nil {
			log.Printf("discovery off: %v", err)
		} else {
			go d.Serve()
			log.Printf("AuraConnect discovery on UDP %d", *discoveryPort)
		}
	}

	httpSrv := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 10 * time.Second}
	if *guardPairAddr != "" && *guardHTTPSAddr == "" {
		log.Fatal("AuraGuard pairing requires -auraguard-https-addr")
	}
	if *guardHTTPSAddr != "" {
		guardDir := *auraGuardDir
		if guardDir == "" {
			guardDir = filepath.Join(filepath.Dir(store.Path()), "auraguard")
		}
		if err := liveguard.Provision(guardDir, g.Vault(), *guardHTTPSAddr, *guardPairAddr); err != nil {
			log.Fatalf("provision AuraGuard: %v", err)
		}
		bound, err := liveguard.StartDeviceHTTP(ctx, *guardHTTPSAddr, guardDir, httpSrv.Handler, srv.GuardedDeviceToken, srv.GuardedAuraConnectHello, g.Vault())
		if err != nil {
			log.Fatalf("start AuraGuard device HTTPS: %v", err)
		}
		srv.GuardDeviceHTTPS = bound
		if err := tsNode.RegisterGuardService(bound.Addr.(*net.TCPAddr).Port, bound.ServeOn); err != nil {
			fatal("register AuraGuard tailnet service: %v", err)
		}
		bound.SetPairingObserver(srv.ObserveGuardPairing)
		bound.SetSecurityObserver(srv.ObserveGuardSecurity)
		if *guardPairAddr != "" {
			pair, err := liveguard.StartPairingHTTPS(ctx, *guardPairAddr, guardDir, bound, srv.GuardDeviceExists)
			if err != nil {
				log.Fatalf("start AuraGuard pairing HTTPS: %v", err)
			}
			srv.GuardPairingHTTPS = pair
			if err := tsNode.RegisterGuardService(pair.Addr.(*net.TCPAddr).Port, pair.ServeOn); err != nil {
				fatal("register AuraGuard tailnet pairing: %v", err)
			}
			log.Printf("AuraGuard pairing HTTPS listening on %s", pair)
		}
		log.Printf("AuraGuard device HTTPS listening on %s", bound)
	}

	// HTTPS on the home network, with AuraCore's own key (see package tlscert). Aura devices learn the port and the
	// key's fingerprint from /api/v1/link/info and from then on only talk to this key.
	var httpsSrv *http.Server
	var httpsMu sync.Mutex
	srv.EnableHTTPS = func() error {
		httpsMu.Lock()
		defer httpsMu.Unlock()
		if httpsSrv != nil {
			active, _, _ := srv.TLSStatus()
			if active != 0 {
				return nil
			}
			_ = httpsSrv.Close()
			httpsSrv = nil
		}
		ta := *tlsAddr
		if ta == "" || ta == "off" {
			host, _, _ := net.SplitHostPort(*addr)
			ta = net.JoinHostPort(host, strconv.Itoa(port+1))
		}
		certs, err := tlscert.OpenSealed(filepath.Join(filepath.Dir(store.Path()), "tls"), store.Get().ServerName, g.Vault())
		if err != nil {
			srv.SetTLSStatus(0, "", err.Error())
			return err
		}
		tln, err := network.ListenHTTPS(ta, *tlsAddr == "" || *tlsAddr == "off")
		if err != nil {
			srv.SetTLSStatus(0, "", err.Error())
			return err
		}
		httpsSrv = &http.Server{Handler: httpSrv.Handler, ReadHeaderTimeout: 10 * time.Second, TLSConfig: certs.TLSConfig()}
		srv.SetTLSStatus(tln.Addr().(*net.TCPAddr).Port, certs.Pin(), "")
		server := httpsSrv
		go func() {
			if err := server.Serve(tls.NewListener(tln, server.TLSConfig)); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Printf("HTTPS stopped: %v", err)
				srv.SetTLSStatus(0, "", err.Error())
			}
		}()
		log.Printf("HTTPS on port %d", tln.Addr().(*net.TCPAddr).Port)
		return nil
	}
	if *tlsAddr != "off" {
		if err := srv.EnableHTTPS(); err != nil {
			log.Printf("HTTPS off: %v", err)
		}
	} else {
		srv.SetTLSStatus(0, "", "HTTPS was disabled in the launch options.")
	}

	// Reconnect the saved tailnet at every app start, not only when settings are edited.
	go func() {
		if err := tsNode.Start(ctx, httpSrv.Handler); err != nil {
			log.Printf("Tailscale could not start: %v", err)
		}
	}()
	local := fmt.Sprintf("http://localhost:%d", port)
	banner(local, store.Path(), port)

	if !store.Get().SetupComplete {
		openBrowser(local+"/setup", *openFlag)
	} else {
		openBrowser(local, *openFlag)
	}

	serveErr := make(chan error, 1)
	go func() { serveErr <- httpSrv.Serve(ln) }()

	action := ""
	select {
	case err := <-serveErr:
		if !errors.Is(err, http.ErrServerClosed) {
			fatal("%v", err)
		}
	case <-ctx.Done():
		log.Printf("AuraCore stopper …")
	case action = <-serverAction:
		log.Printf("AuraCore server action requested: %s", action)
	}

	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	httpSrv.Shutdown(shutdownCtx)
	if httpsSrv != nil {
		httpsSrv.Shutdown(shutdownCtx)
	}
	log.Printf("AuraCore has stopped.")
	return action
}

func restartSelf() error {
	executable, err := os.Executable()
	if err != nil {
		return err
	}
	child := exec.Command(executable, os.Args[1:]...)
	child.Env = os.Environ()
	child.Stdout = os.Stdout
	child.Stderr = os.Stderr
	return child.Start()
}

func ensureIdentity(store *config.Store) {
	cfg := store.Get()
	if cfg.ServerID != "" && cfg.ServerName != "" {
		return
	}
	store.Update(func(c *config.Config) error {
		if c.ServerID == "" {
			b := make([]byte, 8)
			rand.Read(b)
			c.ServerID = "core-" + fmt.Sprintf("%x", b)
		}
		if c.ServerName == "" {
			host, _ := os.Hostname()
			host, _, _ = strings.Cut(host, ".")
			if host == "" {
				c.ServerName = "AuraCore Hub"
			} else {
				c.ServerName = "AuraCore (" + host + ")"
			}
		}
		return nil
	})
}

func banner(local, cfg string, port int) {
	log.Printf("AuraCore is running. Admin page: %s", local)
	log.Printf("Settings: %s", cfg)
}

func setupLog(dir string) func() {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return func() {}
	}
	path := filepath.Join(dir, "auracore.log")
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return func() {}
	}
	log.SetOutput(io.MultiWriter(os.Stderr, f))
	return func() { f.Close() }
}

func fatal(format string, args ...any) {
	log.Printf("FEIL: "+format, args...)
	os.Exit(1)
}

func runningCore(addr string) (string, bool) {
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		return "", false
	}
	url := "http://localhost:" + port
	c := http.Client{Timeout: 2 * time.Second}
	resp, err := c.Get(url + "/api/v1/link/info")
	if err != nil {
		return "", false
	}
	defer resp.Body.Close()
	var buf [512]byte
	n, _ := io.ReadFull(resp.Body, buf[:])
	return url, resp.StatusCode == http.StatusOK && strings.Contains(string(buf[:n]), `"CORE"`)
}

func openBrowser(url, flag string) {
	if flag == "never" {
		return
	}
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "darwin":
		cmd = exec.Command("open", url)
	case "windows":
		cmd = exec.Command("cmd", "/c", "start", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	_ = cmd.Start()
}
