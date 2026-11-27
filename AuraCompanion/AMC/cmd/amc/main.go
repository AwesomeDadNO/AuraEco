// amc is the AuraMusic Companion server: the admin page, and the API that
// Aura apps (AuraAmp, AuraOS) pair with.
//
// It is one file that anyone can double-click: it opens the admin page in the
// browser, writes its log next to its settings, and a second start just opens
// the page of the one already running.
package main

import (
	"context"
	"crypto/rand"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/link"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/web"
)

// version is set at build time: -ldflags "-X main.version=1.0.0".
var version = "dev"

func main() {
	defaultCfg, _ := config.DefaultPath()
	addr := flag.String("addr", ":8484", "address to listen on; Aura apps on the home network need to reach it (use 127.0.0.1:8484 for this machine only)")
	cfgPath := flag.String("config", defaultCfg, "path to the settings file")
	discoveryPort := flag.Int("discovery-port", link.DiscoveryPort, "UDP port for AuraCortex discovery (0 = off)")
	openFlag := flag.String("open", "auto", "open the admin page in the browser: auto, always or never")
	showVersion := flag.Bool("version", false, "print the version and exit")
	flag.Parse()

	if *showVersion {
		fmt.Println("AMC", version)
		return
	}
	if *cfgPath == "" {
		fatal("Fant ingen mappe for innstillinger; start med -config <fil>.")
	}
	closeLog := setupLog(filepath.Dir(*cfgPath))
	defer closeLog()
	log.Printf("AuraMusic Companion %s", version)

	store, err := config.Open(*cfgPath)
	if err != nil {
		fatal("Kunne ikke lese innstillingene: %v", err)
	}

	ln, err := net.Listen("tcp", *addr)
	if err != nil {
		// Started twice (a second double-click): show the one that runs.
		if url, ok := runningAMC(*addr); ok {
			log.Printf("AMC kjører allerede: %s", url)
			openBrowser(url, *openFlag)
			return
		}
		fatal("Kan ikke bruke %s: %v\nEt annet program bruker kanskje porten. Start med -addr :8485 for å bruke en annen.", *addr, err)
	}
	port := ln.Addr().(*net.TCPAddr).Port

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	setupCode := newSetupCode()
	srv := web.New(store, debrid.All(nil), setupCode)
	srv.Port = port
	srv.Version = version
	srv.OnShutdown = stop
	if _, err := srv.Link().EnsureIdentity(); err != nil {
		fatal("%v", err)
	}

	lib := library.New(func() []string {
		c := store.Get()
		return []string{c.MusicDir, c.DownloadDir}
	}, filepath.Dir(store.Path()))
	srv.Library = lib
	lib.OnChange = srv.LibraryChanged
	// Look for new or removed files every minute (cheap: one stat per
	// folder); read everything again every 6 hours to catch edited tags.
	go lib.Run(ctx, time.Minute, 6*time.Hour)

	dl := downloads.New(downloads.Options{
		Path:        filepath.Join(filepath.Dir(store.Path()), "downloads.json"),
		DownloadDir: func() string { return store.Get().DownloadDir },
		Service:     srv.DownloadService,
		Resolve:     srv.ResolveDownload,
		OnDone:      func(downloads.Job) { lib.RequestScan() },
		OnUpdate:    srv.DownloadChanged,
	})
	srv.Downloads = dl
	dlDone := make(chan struct{})
	go func() { dl.Run(ctx); close(dlDone) }()

	if *discoveryPort > 0 {
		d, err := link.ListenDiscovery(*discoveryPort, func() (string, string, int) {
			c := store.Get()
			return c.ServerID, c.ServerName, port
		})
		if err != nil {
			log.Printf("discovery off: %v (apps can still connect by address)", err)
		} else {
			go d.Serve()
			log.Printf("Aura apps can find this server (UDP %d)", *discoveryPort)
		}
	}

	httpSrv := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 10 * time.Second}
	local := fmt.Sprintf("http://localhost:%d", port)
	banner(local, store.Path(), port)
	if store.Get().Admin == nil {
		log.Printf("No admin account yet. On this machine, just open the page; from another device use setup code: %s", setupCode)
	}
	openBrowser(local, *openFlag)

	serveErr := make(chan error, 1)
	go func() { serveErr <- httpSrv.Serve(ln) }()
	select {
	case err := <-serveErr:
		if !errors.Is(err, http.ErrServerClosed) {
			fatal("%v", err)
		}
	case <-ctx.Done():
		log.Printf("AMC stopper …")
	}
	// Finish requests in flight and let the download queue save itself.
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	httpSrv.Shutdown(shutdownCtx)
	select {
	case <-dlDone:
	case <-shutdownCtx.Done():
	}
	log.Printf("AMC er stoppet.")
}

// banner tells someone who double-clicked AMC what is going on.
func banner(local, cfg string, port int) {
	log.Printf("AMC kjører. Admin-siden: %s", local)
	for _, ip := range link.LANAddresses() {
		log.Printf("     fra andre enheter: http://%s", net.JoinHostPort(ip, fmt.Sprint(port)))
	}
	log.Printf("Innstillinger: %s", cfg)
	log.Printf("La AMC kjøre så lenge appene skal bruke den. Stopp med «Stopp AMC» på admin-siden eller Ctrl+C her.")
}

// setupLog writes the log both to the console (when there is one) and to
// amc.log next to the settings, so it can be read when AMC was started by a
// double-click. The file starts over when it passes 5 MB.
func setupLog(dir string) func() {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return func() {}
	}
	path := filepath.Join(dir, "amc.log")
	if info, err := os.Stat(path); err == nil && info.Size() > 5<<20 {
		os.Rename(path, path+".old")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return func() {}
	}
	log.SetOutput(io.MultiWriter(os.Stderr, f))
	return func() { f.Close() }
}

// fatal logs a message and waits a moment before exiting, so a window that
// was opened by a double-click does not vanish before it can be read.
func fatal(format string, args ...any) {
	log.Printf("FEIL: "+format, args...)
	if consoleWindow() {
		fmt.Fprintln(os.Stderr, "\nTrykk Enter for å lukke.")
		fmt.Scanln()
	}
	os.Exit(1)
}

// runningAMC checks whether the program on addr is AMC, and returns its page.
func runningAMC(addr string) (string, bool) {
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		return "", false
	}
	url := "http://localhost:" + port
	c := http.Client{Timeout: 2 * time.Second}
	resp, err := c.Get(url + "/api/link/info")
	if err != nil {
		return "", false
	}
	defer resp.Body.Close()
	var buf [512]byte
	n, _ := io.ReadFull(resp.Body, buf[:])
	return url, resp.StatusCode == http.StatusOK && strings.Contains(strings.ReplaceAll(string(buf[:n]), " ", ""), `"type":"SERVER"`)
}

// newSetupCode returns a random code like "4821-9937".
func newSetupCode() string {
	n, err := rand.Int(rand.Reader, big.NewInt(100_000_000))
	if err != nil {
		fatal("%v", err)
	}
	s := fmt.Sprintf("%08d", n.Int64())
	return s[:4] + "-" + s[4:]
}
