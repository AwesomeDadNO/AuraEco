package amc

import (
	"context"
	_ "embed"
	"log"
	"net/http"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/metadata"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

//go:embed library.html
var libraryHTML []byte

const pageCSP = "default-src 'self'; img-src 'self' https://coverartarchive.org https://archive.org https://*.archive.org; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'"

// Service is AuraCore's music companion: the owner's own music library (scanned from the music
// folder, streamed to Aura apps) and MusicBrainz metadata. It does not search for or download music.
type Service struct {
	store   *config.Store
	dataDir string
	version string
	Port    int

	Library *library.Library

	mu       sync.Mutex
	searches map[string]*searchSlot
	events   hub
	mb       *metadata.MusicBrainz
	mbKey    string

	deviceFrom  func(r *http.Request) config.Device
	adminLogged func(r *http.Request) bool

	// Active says whether music is switched on (AuraMediaEngine). The library is only scanned while it is;
	// nil means always.
	Active      func() bool
	activeCheck time.Duration
}

func New(store *config.Store, dataDir string, version string) *Service {
	return &Service{store: store, dataDir: dataDir, version: version, searches: make(map[string]*searchSlot)}
}

func (s *Service) Start(ctx context.Context) error {
	lib := library.New(func() []string {
		if dir := s.store.Get().EffectiveMusicDir(); dir != "" {
			return []string{dir}
		}
		return nil
	}, s.dataDir)
	s.Library = lib
	lib.OnChange = s.LibraryChanged
	go s.followActive(ctx, func(c context.Context) { lib.Run(c, time.Minute, 6*time.Hour) })
	log.Printf("AMC: music library started")
	return nil
}

// followActive runs run while Active says music is on, stopping it when music is switched off and starting it
// again when it is switched back on.
func (s *Service) followActive(ctx context.Context, run func(context.Context)) {
	every := s.activeCheck
	if every <= 0 {
		every = 5 * time.Second
	}
	tick := time.NewTicker(every)
	defer tick.Stop()
	var cancel context.CancelFunc
	for {
		on := s.Active == nil || s.Active()
		if on && cancel == nil {
			c, stop := context.WithCancel(ctx)
			cancel = stop
			go run(c)
		} else if !on && cancel != nil {
			cancel()
			cancel = nil
			log.Printf("AMC: music library paused (AuraMediaEngine is off)")
		}
		select {
		case <-ctx.Done():
			if cancel != nil {
				cancel()
			}
			return
		case <-tick.C:
		}
	}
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

// Router is where AMC's routes go: a ServeMux, or AuraCore's wrapper that switches them off with the module.
type Router interface {
	Handle(pattern string, h http.Handler)
	HandleFunc(pattern string, fn func(http.ResponseWriter, *http.Request))
}

func (s *Service) RegisterRoutes(
	mux Router,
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

	// Music metadata and search (library + MusicBrainz)
	s.registerMusicRoutes(mux, requireDevice, requireAdmin)
}
