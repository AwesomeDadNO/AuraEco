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
	"syscall"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/backup"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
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

	// Initialize embedded AuraSync module if enabled
	if store.Get().AuraSync.Enabled {
		syncDBPath := store.Get().AuraSync.DBPath
		if syncDBPath == "" {
			syncDBPath = filepath.Join(filepath.Dir(store.Path()), "aurasync.db")
		}
		syncSvc, err := aurasync.New(syncDBPath, func() aurasync.Config {
			c := store.Get()
			return aurasync.Config{
				Enabled: c.AuraSync.Enabled,
				Tokens:  c.AuraSync.Tokens,
			}
		}, func(token string) (aurasync.DeviceScope, bool) {
			c := store.Get()
			hash := auth.HashToken(token)
			for _, d := range c.Devices {
				if d.TokenHash == hash {
					return aurasync.DeviceScope{ID: d.ID, Profiles: d.GrantedSyncProfiles()}, true
				}
			}
			return aurasync.DeviceScope{}, false
		})
		if err != nil {
			log.Printf("AuraSync could not start: %v", err)
		} else {
			srv.AuraSync = syncSvc
			defer syncSvc.Close()
			log.Printf("AuraSync module on")
		}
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
	if err := tsNode.Start(ctx, srv.Handler()); err != nil {
		log.Printf("tailscale: %v", err)
	}
	defer tsNode.Stop()

	if *discoveryPort > 0 {
		d, err := network.ListenDiscovery(*discoveryPort, func() (string, string, int) {
			c := store.Get()
			return c.ServerID, c.ServerName, port
		})
		if err != nil {
			log.Printf("discovery off: %v", err)
		} else {
			go d.Serve()
			log.Printf("AuraConnect discovery on UDP %d", *discoveryPort)
		}
	}

	httpSrv := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 10 * time.Second}

	// HTTPS on the home network, with AuraCore's own key (see package tlscert). Aura devices learn the port and the
	// key's fingerprint from /api/v1/link/info and from then on only talk to this key.
	var httpsSrv *http.Server
	if *tlsAddr != "off" {
		ta := *tlsAddr
		if ta == "" {
			host, _, _ := net.SplitHostPort(*addr)
			ta = net.JoinHostPort(host, strconv.Itoa(port+1))
		}
		certs, err := tlscert.OpenSealed(filepath.Join(filepath.Dir(store.Path()), "tls"), store.Get().ServerName, g.Vault())
		if err != nil {
			log.Printf("HTTPS off: %v", err)
		} else if tln, err := net.Listen("tcp", ta); err != nil {
			log.Printf("HTTPS off: cannot use %s: %v", ta, err)
		} else {
			srv.TLSPort, srv.TLSPin = tln.Addr().(*net.TCPAddr).Port, certs.Pin()
			httpsSrv = &http.Server{Handler: httpSrv.Handler, ReadHeaderTimeout: 10 * time.Second, TLSConfig: certs.TLSConfig()}
			go func() {
				if err := httpsSrv.Serve(tls.NewListener(tln, httpsSrv.TLSConfig)); err != nil && !errors.Is(err, http.ErrServerClosed) {
					log.Printf("HTTPS stopped: %v", err)
				}
			}()
			log.Printf("HTTPS on port %d (key %s…)", srv.TLSPort, certs.Pin()[:12])
		}
	}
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
