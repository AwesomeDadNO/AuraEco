package web

import (
	"context"
	"net/http"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Weather (Yr) and departures (Entur): readable by the admin page and paired devices with remote rights.
func (s *Server) registerInfoRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/info", s.requireAdminOrRemote(s.getInfo))
	mux.Handle("PUT /api/v1/info/place", s.requireAdmin(s.putPlace))
	mux.Handle("GET /api/v1/info/stops/search", s.requireAdmin(s.searchStops))
	mux.Handle("GET /api/v1/info/places/search", s.requireAdmin(s.searchPlaces))
	mux.Handle("PUT /api/v1/info/stops", s.requireAdmin(s.putStops))
}

func (s *Server) getInfo(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	c := s.store.Get().Info
	out := map[string]any{"place": c.Place, "lat": c.Lat, "lon": c.Lon, "stops": c.Stops}
	if wx, err := s.info.Weather(ctx); err != nil {
		out["weather_error"] = err.Error()
	} else if wx != nil {
		out["weather"] = wx
	}
	out["departures"] = s.info.Departures(ctx)
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) putPlace(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Place string  `json:"place"`
		Lat   float64 `json:"lat"`
		Lon   float64 `json:"lon"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.info.SetPlace(in.Place, in.Lat, in.Lon); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	s.getInfo(w, r)
}

func (s *Server) searchStops(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	stops, err := s.info.SearchStops(ctx, r.URL.Query().Get("q"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"stops": stops})
}

func (s *Server) searchPlaces(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	places, err := s.info.SearchPlaces(ctx, r.URL.Query().Get("q"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"places": places})
}

func (s *Server) putStops(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Stops []config.TransitStop `json:"stops"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.info.SetStops(in.Stops); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	s.getInfo(w, r)
}
