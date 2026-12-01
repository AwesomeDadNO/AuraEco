package web

// AuraCore's own scenes on the admin page: save (new or changed), delete, and "save as it is now".

import (
	"crypto/rand"
	"encoding/hex"
	"net/http"
	"slices"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

func (s *Server) putScene(w http.ResponseWriter, r *http.Request) {
	var in config.AuraScene
	if !readJSON(w, r, &in) {
		return
	}
	in.Name, in.Room = strings.TrimSpace(in.Name), strings.TrimSpace(in.Room)
	if err := home.CheckScene(in); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	if in.ID == "" {
		var b [6]byte
		_, _ = rand.Read(b[:])
		in.ID = hex.EncodeToString(b[:])
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := c.SmartHome.Scenes
		if i := slices.IndexFunc(list, func(x config.AuraScene) bool { return x.ID == in.ID }); i >= 0 {
			list[i] = in
		} else if len(list) >= 100 {
			return errTooMany
		} else {
			list = append(list, in)
		}
		c.SmartHome.Scenes = list
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, in)
}

type sceneErr string

func (e sceneErr) Error() string { return string(e) }

const errTooMany = sceneErr("at most 100 scenes")

func (s *Server) deleteScene(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	_, err := s.store.Update(func(c *config.Config) error {
		c.SmartHome.Scenes = slices.DeleteFunc(c.SmartHome.Scenes, func(x config.AuraScene) bool { return x.ID == id })
		// A scene cinema mode used is gone: cinema mode does nothing there instead.
		for _, p := range []*string{&c.SmartHome.Cinema.OnPlay, &c.SmartHome.Cinema.OnPause, &c.SmartHome.Cinema.OnStop} {
			if *p == home.ScenePrefix+id {
				*p = ""
			}
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// captureScene returns steps that put the chosen devices back the way they are now (it does not save).
func (s *Server) captureScene(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Devices []string `json:"devices"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	snap := s.home.Snapshot(r.Context())
	steps := home.Capture(snap.Devices, in.Devices)
	if steps == nil {
		steps = []config.SceneStep{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"steps": steps})
}
