package web

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// AuraConnect on AuraCore (see AURACONNECT.md): one hello, one way to call an operation and one stream of
// pushes, instead of a protocol each for sync, play, backup, home and media. The operations are carried out by
// the same handlers as the older addresses, so both behave exactly alike while the apps move over.

const connectProtocol = 1

// Permissions, named as in AuraConnect (AuraConnect/core), plus the ones only AuraCore grants.
const (
	permPlaybackStatus  = "PLAYBACK_STATUS"
	permPlaybackControl = "PLAYBACK_CONTROL"
	permQueueEdit       = "QUEUE_EDIT"
	permPlaylistSync    = "PLAYLIST_SYNC"
	permWatchlistSync   = "WATCHLIST_SYNC"
	permUserSync        = "USER_SYNC"
	permHomeControl     = "HOME_CONTROL"
	permMediaStream     = "MEDIA_STREAM"
	permMediaDownload   = "MEDIA_DOWNLOAD"
	permCoreMaintain    = "CORE_MAINTAIN"
)

// connectOp is one operation: the channel it belongs to, who may call it, and the route that carries it out.
type connectOp struct {
	channel, perm, method, path string
	// build, when set, turns the arguments into the request body itself (and may refuse them).
	build func(args map[string]any) (any, error)
}

// playbackAction is how a playback.* operation is put to a device through AuraCore's remote hub.
var playbackAction = map[string]string{
	"playback.play": "RESUME", "playback.pause": "PAUSE", "playback.seek": "SEEK",
	"playback.next": "PLAY_NEXT_EPISODE", "playback.handoff": "HANDOFF",
}

func playbackCommand(op string) func(map[string]any) (any, error) {
	return func(args map[string]any) (any, error) {
		target, _ := args["device"].(string)
		if target == "" {
			return nil, fmt.Errorf("name the device to control (args.device)")
		}
		action := playbackAction[op]
		if op == "playback.play" && args["media_id"] != nil {
			action = "PLAY_TARGET"
		}
		payload := map[string]any{}
		for k, v := range args {
			if k != "device" {
				payload[k] = v
			}
		}
		return remote.RemoteCommand{Type: remote.TypeRemoteCommand, TargetDeviceID: target, Action: action, Payload: payload}, nil
	}
}

var connectOps = func() map[string]connectOp {
	ops := map[string]connectOp{
		"link.me":      {channel: "link", method: "GET", path: "/api/v1/link/me"},
		"devices.list": {channel: "link", method: "GET", path: "/api/v1/link/devices"},

		"sync.state":            {channel: "sync", perm: permUserSync, method: "GET", path: "/api/v1/sync/state"},
		"sync.pull":             {channel: "sync", perm: permUserSync, method: "GET", path: "/api/v1/sync/events"},
		"sync.push":             {channel: "sync", perm: permUserSync, method: "POST", path: "/api/v1/sync/events"},
		"sync.continue":         {channel: "sync", perm: permWatchlistSync, method: "GET", path: "/api/v1/sync/continue-watching"},
		"sync.progress.set":     {channel: "sync", perm: permWatchlistSync, method: "POST", path: "/api/v1/sync/progress"},
		"sync.progress.remove":  {channel: "sync", perm: permWatchlistSync, method: "DELETE", path: "/api/v1/sync/progress/{mediaId}"},
		"sync.watchlist.get":    {channel: "sync", perm: permWatchlistSync, method: "GET", path: "/api/v1/sync/watchlist"},
		"sync.watchlist.set":    {channel: "sync", perm: permWatchlistSync, method: "POST", path: "/api/v1/sync/watchlist"},
		"sync.watchlist.remove": {channel: "sync", perm: permWatchlistSync, method: "DELETE", path: "/api/v1/sync/watchlist/{mediaId}"},
		"sync.likes.get":        {channel: "sync", perm: permUserSync, method: "GET", path: "/api/v1/sync/likes"},
		"sync.likes.set":        {channel: "sync", perm: permUserSync, method: "POST", path: "/api/v1/sync/likes"},
		"sync.likes.remove":     {channel: "sync", perm: permUserSync, method: "DELETE", path: "/api/v1/sync/likes"},
		"sync.playlists.get":    {channel: "sync", perm: permPlaylistSync, method: "GET", path: "/api/v1/sync/playlists"},
		"sync.playlists.create": {channel: "sync", perm: permPlaylistSync, method: "POST", path: "/api/v1/sync/playlists"},
		"sync.playlists.remove": {channel: "sync", perm: permPlaylistSync, method: "DELETE", path: "/api/v1/sync/playlists/{id}"},
		"sync.playlists.items":  {channel: "sync", perm: permPlaylistSync, method: "GET", path: "/api/v1/sync/playlists/{id}/items"},
		"sync.playlists.items.add": {channel: "sync", perm: permPlaylistSync, method: "POST",
			path: "/api/v1/sync/playlists/{id}/items"},
		"sync.playlists.items.remove": {channel: "sync", perm: permPlaylistSync, method: "DELETE",
			path: "/api/v1/sync/playlists/{id}/items/{itemId}"},

		"photos.list":   {channel: "photos", perm: permUserSync, method: "GET", path: "/api/v1/photos"},
		"photos.remove": {channel: "photos", perm: permUserSync, method: "DELETE", path: "/api/v1/photos/{id}"},
		"photos.sorted": {channel: "photos", perm: permUserSync, method: "GET", path: "/api/v1/photos/sorted"},

		"play.state": {channel: "play", perm: permPlaybackStatus, method: "POST", path: "/api/v1/remote/state"},

		"backup.status": {channel: "backup", perm: permCoreMaintain, method: "GET", path: "/api/v1/link/maintenance"},
		"backup.errors": {channel: "backup", perm: permCoreMaintain, method: "GET", path: "/api/v1/link/maintenance/errors"},
		"backup.now":    {channel: "backup", perm: permCoreMaintain, method: "POST", path: "/api/v1/link/maintenance/backup"},
		"core.restart":  {channel: "backup", perm: permCoreMaintain, method: "POST", path: "/api/v1/link/maintenance/restart"},

		"home.get":    {channel: "home", perm: permHomeControl, method: "GET", path: "/api/v1/home"},
		"home.action": {channel: "home", perm: permHomeControl, method: "POST", path: "/api/v1/home/action"},

		"media.home":   {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media"},
		"media.movies": {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media/movies"},
		"media.movie":  {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media/movies/{id}"},
		"media.shows":  {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media/shows"},
		"media.show":   {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media/shows/{id}"},
		"media.search": {channel: "media", perm: permMediaStream, method: "GET", path: "/api/v1/media/search"},

		"music.artists": {channel: "music", perm: permMediaStream, method: "GET", path: "/api/v1/library/artists"},
		"music.albums":  {channel: "music", perm: permMediaStream, method: "GET", path: "/api/v1/library/albums"},
		"music.tracks":  {channel: "music", perm: permMediaStream, method: "GET", path: "/api/v1/library/tracks"},
		"music.search":  {channel: "music", perm: permMediaStream, method: "GET", path: "/api/v1/library/search"},
		"music.status":  {channel: "music", perm: permMediaStream, method: "GET", path: "/api/v1/music/status"},
	}
	for op := range playbackAction {
		ops[op] = connectOp{channel: "play", perm: permPlaybackControl, method: "POST", path: "/api/v1/remote/command",
			build: playbackCommand(op)}
	}
	return ops
}()

// connectCaller is who is on the other end: a paired device, or the admin page.
type connectCaller struct {
	dev   config.Device
	admin bool
}

func (c connectCaller) perms() map[string]bool {
	p := map[string]bool{permPlaybackStatus: true, permPlaylistSync: true, permWatchlistSync: true, permUserSync: true}
	if c.admin || c.dev.CanRemote {
		p[permPlaybackControl], p[permQueueEdit], p[permHomeControl] = true, true, true
	}
	if c.admin || c.dev.CanStream {
		p[permMediaStream] = true
	}
	if c.admin || c.dev.CanDownload {
		p[permMediaDownload] = true
	}
	if c.admin || c.dev.CanMaintain {
		p[permCoreMaintain] = true
	}
	return p
}

// connectWho checks the caller as every device route does (token, then the encrypted-connection rule).
func (s *Server) connectWho(w http.ResponseWriter, r *http.Request) (connectCaller, bool) {
	if token := auth.BearerToken(r); token != "" {
		dev, ok := s.devices.AuthenticateToken(token)
		if ok {
			return connectCaller{dev: dev}, s.deviceTransportOK(w, r, dev)
		}
	} else if _, ok := s.loggedIn(r); ok {
		return connectCaller{admin: true}, true
	}
	writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unpaired", "detail": "Pair this device with AuraCore first."})
	return connectCaller{}, false
}

// channelsOn are the channels this AuraCore serves right now, with their versions.
func (s *Server) channelsOn() map[string]int {
	ch := map[string]int{"link": 1, "play": 1, "backup": 1}
	if s.AuraSync != nil {
		ch["sync"] = 1
		ch["photos"] = 1
	}
	if s.kernel == nil || s.kernel.Enabled("home") {
		ch["home"] = 1
	}
	if s.mediaOn() {
		ch["media"] = 1
		if s.AMC != nil {
			ch["music"] = 1
		}
	}
	return ch
}

func (s *Server) connectHello(w http.ResponseWriter, r *http.Request) {
	c, ok := s.connectWho(w, r)
	if !ok {
		return
	}
	perms, channels := c.perms(), s.channelsOn()
	var ops, granted []string
	for name, op := range connectOps {
		if _, on := channels[op.channel]; on && (op.perm == "" || perms[op.perm]) {
			ops = append(ops, name)
		}
	}
	for p := range perms {
		granted = append(granted, p)
	}
	sort.Strings(ops)
	sort.Strings(granted)
	cfg := s.store.Get()
	out := map[string]any{
		"protocol": "auraconnect", "version": connectProtocol,
		"server":   map[string]any{"id": cfg.ServerID, "name": cfg.ServerName, "type": "CORE"},
		"channels": channels, "permissions": granted, "ops": ops,
	}
	if !c.admin {
		out["device"] = map[string]any{"id": c.dev.ID, "name": c.dev.Name, "type": c.dev.Type}
	}
	writeJSON(w, http.StatusOK, out)
}

type connectResult struct {
	OK      bool           `json:"ok"`
	Data    map[string]any `json:"data,omitempty"`
	Error   string         `json:"error,omitempty"`
	Message string         `json:"message,omitempty"`
}

func callFailed(code, msg string) connectResult { return connectResult{Error: code, Message: msg} }

func (s *Server) connectCall(w http.ResponseWriter, r *http.Request) {
	c, ok := s.connectWho(w, r)
	if !ok {
		return
	}
	var in struct {
		Op   string         `json:"op"`
		Args map[string]any `json:"args"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&in); err != nil {
		writeJSON(w, http.StatusOK, callFailed("BAD_REQUEST", "The call is not valid JSON."))
		return
	}
	writeJSON(w, http.StatusOK, s.runConnectOp(r, c, in.Op, in.Args))
}

// runConnectOp carries out one operation through the route that serves it, as the caller.
func (s *Server) runConnectOp(r *http.Request, c connectCaller, name string, args map[string]any) connectResult {
	op, known := connectOps[name]
	if !known {
		return callFailed("UNKNOWN_OPERATION", "AuraCore has no operation "+name+".")
	}
	if _, on := s.channelsOn()[op.channel]; !on {
		return callFailed("UNAVAILABLE", "That part of AuraCore is switched off.")
	}
	if op.perm != "" && !c.perms()[op.perm] {
		return callFailed("NOT_ALLOWED", "This device may not do that ("+op.perm+").")
	}
	root := s.root.Load()
	if root == nil {
		return callFailed("FAILED", "AuraCore is starting.")
	}
	rest := map[string]any{}
	for k, v := range args {
		rest[k] = v
	}
	path := op.path
	for {
		i := strings.Index(path, "{")
		if i < 0 {
			break
		}
		j := strings.Index(path[i:], "}") + i
		key := path[i+1 : j]
		v, ok := rest[key]
		if !ok || v == nil || fmt.Sprint(v) == "" {
			return callFailed("BAD_REQUEST", "Missing argument "+key+".")
		}
		delete(rest, key)
		path = path[:i] + url.PathEscape(fmt.Sprint(v)) + path[j+1:]
	}
	var body io.Reader = http.NoBody
	switch {
	case op.build != nil:
		v, err := op.build(rest)
		if err != nil {
			return callFailed("BAD_REQUEST", err.Error())
		}
		b, _ := json.Marshal(v)
		body = bytes.NewReader(b)
	case op.method == "GET":
		q := url.Values{}
		for k, v := range rest {
			switch v.(type) {
			case map[string]any, []any:
				return callFailed("BAD_REQUEST", "Argument "+k+" must be a plain value.")
			}
			q.Set(k, fmt.Sprint(v))
		}
		if len(q) > 0 {
			path += "?" + q.Encode()
		}
	default:
		b, err := json.Marshal(rest)
		if err != nil {
			return callFailed("BAD_REQUEST", "The arguments cannot be sent.")
		}
		body = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(r.Context(), op.method, path, body)
	if err != nil {
		return callFailed("BAD_REQUEST", err.Error())
	}
	for k, v := range r.Header {
		switch http.CanonicalHeaderKey(k) {
		case "Content-Length", "Accept-Encoding", "Content-Type":
		default:
			req.Header[k] = v
		}
	}
	req.Header.Set("Content-Type", "application/json")
	req.RemoteAddr, req.TLS, req.Host = r.RemoteAddr, r.TLS, r.Host
	rec := &opRecorder{header: http.Header{}, status: http.StatusOK}
	(*root).ServeHTTP(rec, req)
	return opResult(rec)
}

// opRecorder keeps what a route answered to an operation.
type opRecorder struct {
	header http.Header
	status int
	body   bytes.Buffer
	wrote  bool
}

func (o *opRecorder) Header() http.Header { return o.header }
func (o *opRecorder) WriteHeader(code int) {
	if !o.wrote {
		o.status, o.wrote = code, true
	}
}
func (o *opRecorder) Write(b []byte) (int, error) {
	o.wrote = true
	if o.body.Len()+len(b) > 8<<20 {
		return 0, fmt.Errorf("answer too large")
	}
	return o.body.Write(b)
}

func opResult(rec *opRecorder) connectResult {
	var v any
	if rec.body.Len() > 0 {
		if err := json.Unmarshal(rec.body.Bytes(), &v); err != nil {
			return callFailed("FAILED", "AuraCore did not answer with data.")
		}
	}
	data, _ := v.(map[string]any)
	if list, isList := v.([]any); isList {
		data = map[string]any{"items": list}
	}
	if rec.status >= 200 && rec.status < 300 {
		return connectResult{OK: true, Data: data}
	}
	msg := ""
	for _, k := range []string{"detail", "error", "message"} {
		if s, ok := data[k].(string); ok && s != "" {
			msg = s
			break
		}
	}
	code := "FAILED"
	switch rec.status {
	case http.StatusBadRequest, http.StatusRequestEntityTooLarge, http.StatusUnsupportedMediaType, http.StatusConflict:
		code = "BAD_REQUEST"
	case http.StatusUnauthorized:
		code = "NOT_PAIRED"
	case http.StatusForbidden:
		code = "NOT_ALLOWED"
	case http.StatusServiceUnavailable:
		code = "UNAVAILABLE"
	case http.StatusBadGateway, http.StatusGatewayTimeout:
		code = "UNREACHABLE"
	case http.StatusTooManyRequests:
		code = "DENIED"
	}
	return connectResult{Error: code, Message: msg, Data: data}
}

// ---- Pushes ------------------------------------------------------------------------------------------------

type connectPush struct {
	Op   string `json:"op"`
	Args any    `json:"args"`
}

// remotePush turns a message from the remote hub into the operation AuraConnect knows it as.
func remotePush(msg []byte) (connectPush, bool) {
	var m struct {
		Type  string          `json:"type"`
		State json.RawMessage `json:"state"`
		remote.RemoteCommand
	}
	if json.Unmarshal(msg, &m) != nil {
		return connectPush{}, false
	}
	switch m.Type {
	case remote.TypeSessionState:
		var st map[string]any
		if json.Unmarshal(m.State, &st) != nil {
			return connectPush{}, false
		}
		return connectPush{Op: "play.state", Args: st}, true
	case remote.TypeRemoteCommand:
		op := ""
		for name, action := range playbackAction {
			if action == m.Action {
				op = name
			}
		}
		if m.Action == "PLAY_TARGET" {
			op = "playback.play"
		}
		if op == "" {
			op = "playback." + strings.ToLower(m.Action)
		}
		args := map[string]any{"from": m.SenderDeviceID}
		for k, v := range m.Payload {
			args[k] = v
		}
		return connectPush{Op: op, Args: args}, true
	}
	return connectPush{}, false
}

// connectEvents streams pushes as server-sent events: "event: call" with {op, args}. ?channels=play,sync picks
// channels; the caller only gets those its permissions allow.
func (s *Server) connectEvents(w http.ResponseWriter, r *http.Request) {
	c, ok := s.connectWho(w, r)
	if !ok {
		return
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming unsupported")
		return
	}
	want := map[string]bool{}
	for _, ch := range strings.Split(r.URL.Query().Get("channels"), ",") {
		if ch = strings.TrimSpace(ch); ch != "" {
			want[ch] = true
		}
	}
	perms, on := c.perms(), s.channelsOn()
	use := func(channel, perm string) bool {
		_, isOn := on[channel]
		return isOn && perms[perm] && (len(want) == 0 || want[channel])
	}
	ctx := r.Context()
	out := make(chan connectPush, 64)
	send := func(p connectPush) {
		select {
		case out <- p:
		default: // a slow reader misses pushes rather than holding up AuraCore
		}
	}
	var started []string
	if use("play", permPlaybackStatus) {
		id := c.dev.ID
		if c.admin {
			id = "connect-admin"
		}
		ch := s.remoteHub.Subscribe(id)
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case msg := <-ch:
					if p, ok := remotePush(msg); ok {
						send(p)
					}
				}
			}
		}()
		started = append(started, "play")
	}
	if use("sync", permUserSync) && s.AuraSync != nil {
		if profile, ok := s.AuraSync.ProfileOf(r); ok {
			ch, stop := s.AuraSync.Subscribe(profile)
			go func() {
				defer stop()
				for {
					select {
					case <-ctx.Done():
						return
					case e, open := <-ch:
						if active, allowed := s.AuraSync.ProfileOf(r); !open || !allowed || active != profile {
							return
						}
						send(connectPush{Op: "sync.event", Args: e})
					}
				}
			}()
			started = append(started, "sync")
		}
	}
	if use("home", permHomeControl) {
		ch, stop := s.home.SubscribeEvents()
		go func() {
			defer stop()
			for {
				select {
				case <-ctx.Done():
					return
				case e := <-ch:
					send(connectPush{Op: "home.event", Args: e})
				}
			}
		}()
		started = append(started, "home")
	}

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")
	hello, _ := json.Marshal(map[string]any{"protocol": "auraconnect", "version": connectProtocol, "channels": started})
	fmt.Fprintf(w, "event: hello\ndata: %s\n\n", hello)
	flusher.Flush()
	ping := time.NewTicker(20 * time.Second)
	defer ping.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ping.C:
			_, _ = io.WriteString(w, ": ping\n\n")
		case p := <-out:
			b, err := json.Marshal(p)
			if err != nil {
				continue
			}
			fmt.Fprintf(w, "event: call\ndata: %s\n\n", b)
		}
		flusher.Flush()
	}
}
