package web

// AuraHome's automations: "when this happens, do that" (automate package), saved in the settings and run while
// AuraHome is on.

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"log"
	"net/http"
	"slices"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/automate"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// automations is the engine while AuraHome runs (nil otherwise), so "Run now" uses the same cooldown.
func (s *Server) automationEngine() *automate.Engine {
	if s.kernel == nil {
		return nil
	}
	return &automate.Engine{
		List: func() []config.Automation { return s.store.Get().SmartHome.Automations },
		Do: func(ctx context.Context, st config.SceneStep) error {
			return s.home.Do(ctx, home.Action{EntityID: st.EntityID, Action: st.Action, Value: st.Value, Option: st.Option})
		},
		Thing: s.kernel.Home.Thing,
		Report: func(a config.Automation, failed int, err error) {
			data := map[string]any{"name": a.Name, "steps": len(a.Do)}
			if failed > 0 {
				data["failed"] = failed
				log.Printf("Automation %q: %d of %d steps failed: %v", a.Name, failed, len(a.Do), err)
			}
			s.emit(core.Event{Source: "automate", Kind: "home.automation", Subject: a.ID, Data: data})
		},
	}
}

// runAutomations runs while AuraHome is on.
func (s *Server) runAutomations(ctx context.Context) {
	e := s.automationEngine()
	if e == nil {
		return
	}
	events, stop := s.kernel.Events.Subscribe()
	defer stop()
	s.automationsMu.Lock()
	s.automations = e
	s.automationsMu.Unlock()
	defer func() {
		s.automationsMu.Lock()
		if s.automations == e {
			s.automations = nil
		}
		s.automationsMu.Unlock()
	}()
	e.Run(ctx, events)
}

func (s *Server) getAutomations(w http.ResponseWriter, r *http.Request) {
	list := s.store.Get().SmartHome.Automations
	if list == nil {
		list = []config.Automation{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"automations": list, "triggers": automate.Triggers})
}

func (s *Server) putAutomation(w http.ResponseWriter, r *http.Request) {
	var in config.Automation
	if !readJSON(w, r, &in) {
		return
	}
	in.Name = strings.TrimSpace(in.Name)
	if err := automate.Check(in); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	if in.ID == "" {
		var b [6]byte
		_, _ = rand.Read(b[:])
		in.ID = hex.EncodeToString(b[:])
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := slices.Clone(c.SmartHome.Automations)
		if i := slices.IndexFunc(list, func(x config.Automation) bool { return x.ID == in.ID }); i >= 0 {
			list[i] = in
		} else if len(list) >= automate.MaxCount {
			return errors.New("at most 100 automations")
		} else {
			list = append(list, in)
		}
		c.SmartHome.Automations = list
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, in)
}

func (s *Server) deleteAutomation(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	_, err := s.store.Update(func(c *config.Config) error {
		c.SmartHome.Automations = slices.DeleteFunc(slices.Clone(c.SmartHome.Automations), func(x config.Automation) bool { return x.ID == id })
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// runAutomation runs an automation's steps now, whatever its trigger and limits say ("Try it").
func (s *Server) runAutomation(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	list := s.store.Get().SmartHome.Automations
	i := slices.IndexFunc(list, func(x config.Automation) bool { return x.ID == id })
	if i < 0 {
		writeErr(w, http.StatusNotFound, "No such automation.")
		return
	}
	s.automationsMu.Lock()
	e := s.automations
	s.automationsMu.Unlock()
	if e == nil {
		writeErr(w, http.StatusConflict, "AuraHome is not running.")
		return
	}
	if !e.Start(context.WithoutCancel(r.Context()), list[i]) {
		writeErr(w, http.StatusTooManyRequests, "It just ran. Try again in a few seconds.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
