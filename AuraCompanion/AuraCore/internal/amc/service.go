package amc

import (
	"context"
	_ "embed"
	"log"
	"net/http"
	"path/filepath"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/metadata"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

//go:embed library.html
var libraryHTML []byte

const pageCSP = "default-src 'self'; img-src 'self' https://coverartarchive.org https://archive.org https://*.archive.org; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'"

type Service struct {
	store     *config.Store
	providers []debrid.Downloader
	dataDir   string
	version   string
	Port      int

	Library   *library.Library
	Downloads *downloads.Manager

	mu       sync.Mutex
	sources  map[string]cachedSource
	searches map[string]*searchSlot
	events   hub
	mb       *metadata.MusicBrainz
	mbKey    string

	deviceFrom  func(r *http.Request) config.Device
	adminLogged func(r *http.Request) bool
}

func New(store *config.Store, dataDir string, version string) *Service {
	providers := []debrid.Downloader{
		&debrid.Torbox{BaseURL: "https://api.torbox.app"},
		&debrid.RealDebrid{BaseURL: "https://api.real-debrid.com"},
	}
	return &Service{
		store:     store,
		providers: providers,
		dataDir:   dataDir,
		version:   version,
		sources:   make(map[string]cachedSource),
		searches:  make(map[string]*searchSlot),
	}
}

func (s *Service) Start(ctx context.Context) error {
	lib := library.New(func() []string {
		c := s.store.Get()
		musicDir := c.EffectiveMusicDir()
		downloadDir := c.EffectiveDownloadDir()
		var dirs []string
		if musicDir != "" {
			dirs = append(dirs, musicDir)
		}
		if downloadDir != "" && downloadDir != musicDir {
			dirs = append(dirs, downloadDir)
		}
		return dirs
	}, s.dataDir)
	s.Library = lib
	lib.OnChange = s.LibraryChanged

	go lib.Run(ctx, time.Minute, 6*time.Hour)

	dl := downloads.New(downloads.Options{
		Path: filepath.Join(s.dataDir, "downloads.json"),
		DownloadDir: func() string {
			return s.store.Get().EffectiveDownloadDir()
		},
		Service:  s.DownloadService,
		Resolve:  s.ResolveDownload,
		OnDone:   func(downloads.Job) { lib.RequestScan() },
		OnUpdate: s.DownloadChanged,
	})
	s.Downloads = dl

	go dl.Run(ctx)
	log.Printf("AMC: musikkbibliotek og nedlastingsmotor startet")
	return nil
}

func (s *Service) Close() {
	// background goroutines follow ctx from Start
}

func (s *Service) serverID() string {
	return s.store.Get().ServerID
}

func (s *Service) serverName() string {
	return s.store.Get().ServerName
}

func (s *Service) canDownload() bool {
	return s.Downloads != nil && s.downloadServiceName() != "" && s.store.Get().EffectiveDownloadDir() != ""
}

func (s *Service) RegisterRoutes(
	mux *http.ServeMux,
	requireDevice func(http.HandlerFunc) http.Handler,
	requireAdmin func(http.HandlerFunc) http.Handler,
	deviceFrom func(*http.Request) config.Device,
	adminLogged func(*http.Request) bool,
) {
	s.deviceFrom = deviceFrom
	s.adminLogged = adminLogged

	// Web UI
	mux.HandleFunc("GET /library", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Security-Policy", pageCSP)
		w.Write(libraryHTML)
	})

	// Library Routes
	s.registerLibraryRoutes(mux, requireDevice, requireAdmin)

	// Music & Download Routes
	s.registerMusicRoutes(mux, requireDevice, requireAdmin)
}
