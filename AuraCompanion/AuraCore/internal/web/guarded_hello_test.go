package web

import (
	"bufio"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/signurl"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

func TestAuraGuardPilotUsesCurrentAuraCoreDeviceGrants(t *testing.T) {
	server, _ := securityServer(t)
	pair := func(id string) string {
		t.Helper()
		code, err := server.devices.NewAdminCode()
		if err != nil {
			t.Fatal(err)
		}
		token, _, err := server.devices.ClaimCode(code.Code, id, id, "DESKTOP")
		if err != nil {
			t.Fatal(err)
		}
		return token
	}
	const deviceID = "guard-client"
	token := pair(deviceID)
	otherToken := pair("other-client")
	_, err := server.store.Update(func(cfg *config.Config) error {
		device := cfg.Devices[deviceID]
		device.SyncProfiles = []string{"guard-profile"}
		cfg.Devices[deviceID] = device
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	// macOS and Linux test runners may create the test directory with a
	// permissive umask. The pilot requires an explicitly private child.
	dir := filepath.Join(t.TempDir(), "pilot")
	if err := os.Mkdir(dir, 0700); err != nil {
		t.Fatal(err)
	}
	store, err := auraconnect.Open(filepath.Join(dir, "core.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	if _, err := store.MergeAndSave(auraconnect.AuraSnapshot{Core: auraconnect.CoreBundle{ActiveProfileID: "other-profile"}}); err != nil {
		t.Fatal(err)
	}
	server.AuraConnect = auraconnect.NewHub(store)
	serverLeaf, serverKey := pilotIdentity(t, "localhost", x509.ExtKeyUsageServerAuth)
	authority, authorityKey := pilotIdentity(t, "device-ca", 0)
	deviceLeaf, deviceKey := pilotIdentity(t, "client", x509.ExtKeyUsageClientAuth, tls.Certificate{
		Leaf: authority, PrivateKey: authorityKey,
	})
	writePEM := func(name, kind string, der []byte) {
		t.Helper()
		if err := os.WriteFile(filepath.Join(dir, name), pem.EncodeToMemory(&pem.Block{Type: kind, Bytes: der}), 0600); err != nil {
			t.Fatal(err)
		}
	}
	serverKeyDER, err := x509.MarshalPKCS8PrivateKey(serverKey)
	if err != nil {
		t.Fatal(err)
	}
	writePEM("server.pem", "CERTIFICATE", serverLeaf.Raw)
	writePEM("server.key", "PRIVATE KEY", serverKeyDER)
	writePEM("device-ca.pem", "CERTIFICATE", authority.Raw)
	authorityKeyDER, err := x509.MarshalPKCS8PrivateKey(authorityKey)
	if err != nil {
		t.Fatal(err)
	}
	writePEM("device-ca.key", "PRIVATE KEY", authorityKeyDER)
	registryDir := filepath.Join(dir, "registry")
	if err := os.Mkdir(registryDir, 0700); err != nil {
		t.Fatal(err)
	}
	registry, err := auraguard.OpenDeviceRegistry(registryDir)
	if err != nil {
		t.Fatal(err)
	}
	pin := auraguard.PublicKeyPin(deviceLeaf)
	if err := registry.Register(pin); err != nil {
		t.Fatal(err)
	}
	links, err := json.Marshal(map[string]string{hex.EncodeToString(pin[:]): deviceID})
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "device-links.json"), links, 0600); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	address, err := liveguard.Start(ctx, "127.0.0.1:0", dir, server.GuardedAuraConnectHello)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(serverLeaf)
	clientTLS, err := auraguard.ClientTLS(tls.Certificate{Certificate: [][]byte{deviceLeaf.Raw}, PrivateKey: deviceKey},
		roots, "localhost", auraguard.PublicKeyPin(serverLeaf))
	if err != nil {
		t.Fatal(err)
	}
	connect := func() *auraguard.RecordClient {
		t.Helper()
		raw, err := net.DialTimeout("tcp", address.String(), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		client, err := auraguard.OpenRecordTransport(raw, clientTLS)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(client.Close)
		return client
	}
	request := func(operation, bearer string) []byte {
		value, _ := json.Marshal(map[string]string{"operation": operation, "token": bearer})
		return value
	}
	if _, err := connect().Exchange(request("core.hello", otherToken)); err == nil {
		t.Fatal("accepted token for another device")
	}
	if _, err := connect().Exchange(request("playback.pause", token)); err == nil {
		t.Fatal("accepted an operation outside the pilot scope")
	}
	c := connect()
	payload, err := c.Exchange(request("core.hello", token))
	if err != nil {
		t.Fatal(err)
	}
	var hello auraconnect.Hello
	if err := json.Unmarshal(payload, &hello); err != nil ||
		hello.Role != "core" || hello.ActiveProfileID != "guard-profile" || hello.SnapshotAt != 0 {
		t.Fatalf("unexpected profile scope: %s, %v", payload, err)
	}
	db, err := database.Open(filepath.Join(dir, "profiles.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	server.db = db
	for _, id := range []string{"guard-profile", "other-profile"} {
		if err := db.SaveUserProfile(ctx, database.UserProfile{ProfileID: id, Name: id}); err != nil {
			t.Fatal(err)
		}
	}
	mux := http.NewServeMux()
	mux.Handle("PUT /api/v1/link/auraguard", server.requireDevice(server.setConnectionGuard))
	mux.Handle("GET /api/v1/link/auraguard", server.requireDevice(server.guardConnectionStatus))
	mux.Handle("GET /api/v1/profiles", server.requireProfileReader(server.listProfiles))
	mux.Handle("GET /api/v1/profiles/{id}/tmdb_rules", server.requireProfileReader(server.getProfileTMDBRules))
	mux.Handle("PUT /api/v1/profiles/{id}/tmdb_rules", server.requireProfileManager(server.putProfileTMDBRules))
	for _, route := range []string{"GET /api/v1/home", "GET /api/v1/home/events", "POST /api/v1/home/action"} {
		mux.Handle(route, server.requireAdminOrRemote(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusNoContent) }))
	}
	mux.Handle("POST /api/v1/link/invite", server.requireDevice(server.deviceNewCode))
	mux.Handle("POST /api/v1/link/apps", server.requireDevice(server.registerSiblingApp))
	mux.Handle("POST /api/v1/tailnet/join", server.requireDevice(server.tailnetJoin))
	mux.Handle("GET /api/v1/link/devices", server.requireDevice(server.linkDevices))
	mux.Handle("GET /api/v1/link/maintenance", server.requireMaintenance(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusNoContent) }))
	mux.Handle("GET /api/v1/link/me", server.requireDevice(server.linkMe))
	mux.Handle("DELETE /api/v1/link/me", server.requireDevice(server.deviceUnpair))
	syncMux := http.NewServeMux()
	server.AuraConnect.SetAuthorizer(server.authorizeAuraConnect)
	server.AuraConnect.RegisterRoutes(syncMux)
	mux.Handle("/api/auraconnect/", server.guardedSyncRoute(syncMux))

	mux.Handle("GET /api/v1/media/movies", server.mediaReader(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("profile") != "guard-profile" {
			t.Error("media request reached a different profile")
		}
		w.WriteHeader(http.StatusNoContent)
	}, false))

	mux.Handle("GET /api/v1/media/stream/{id}", server.mediaReader(func(w http.ResponseWriter, r *http.Request) {
		http.ServeContent(w, r, "test.mp4", time.Time{}, strings.NewReader("0123456789"))
	}, true))

	server.remoteHub = remote.NewHub()
	mux.Handle("GET /api/v1/remote/stream", server.requireDevice(server.remoteStream))
	mux.Handle("POST /api/v1/remote/state", server.requireDevice(server.remotePublishState))
	mux.Handle("POST /api/v1/remote/command", server.requireDevice(server.remoteCommand))

	handler := server.enforceDeviceGuard(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := server.loggedIn(r); ok || r.Header.Get("Cookie") != "" {
			t.Error("device HTTPS granted browser authentication")
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		mux.ServeHTTP(w, r)
	}))
	httpsAddress, err := liveguard.StartDeviceHTTP(ctx, "127.0.0.1:0", dir, handler, server.GuardedDeviceToken, server.GuardedAuraConnectHello)
	if err != nil {
		t.Fatal(err)
	}
	bootstrap, err := liveguard.StartPairingHTTPS(ctx, "127.0.0.1:0", dir, httpsAddress, server.GuardDeviceExists)
	if err != nil {
		t.Fatal(err)
	}
	server.GuardPairingHTTPS = bootstrap
	server.GuardDeviceHTTPS = httpsAddress
	ordinary := server.enforceDeviceGuard(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	if w := send(ordinary, http.MethodGet, "/api/v1/link/me", "192.0.2.10:4000", "core", "", "Authorization", "Bearer "+token); w.Code != http.StatusUpgradeRequired {
		t.Fatalf("bearer-only request for bound device returned %d", w.Code)
	}
	if w := send(ordinary, http.MethodGet, "/api/v1/link/me", "192.0.2.10:4000", "core", "", "Authorization", "Bearer "+otherToken); w.Code != http.StatusNoContent {
		t.Fatalf("unbound device was blocked: %d", w.Code)
	}
	signed := signurl.For(server.store, deviceID).URL("/api/library/stream/example")
	if w := send(ordinary, http.MethodGet, signed, "192.0.2.10:4000", "core", ""); w.Code != http.StatusUpgradeRequired {
		t.Fatalf("legacy signed resource for bound device returned %d", w.Code)
	}

	admin := http.NewServeMux()
	admin.Handle("POST /api/v1/admin/devices/{id}/auraguard/offer", server.requireAdmin(server.offerGuardPairing))
	path := "/api/v1/admin/devices/other-client/auraguard/offer"
	header := "X-Aura-Profile-Management"
	if w := send(admin, http.MethodPost, path, "192.0.2.10:1000", "localhost", "", header, "1"); w.Code != 401 {
		t.Fatalf("unexpected status for unauthorized enrollment offer: %d", w.Code)
	}
	w := send(admin, http.MethodPost, path, "127.0.0.1:1000", "localhost", "", header, "1")
	var bundle liveguard.PairingBundle
	if err := json.Unmarshal(w.Body.Bytes(), &bundle); err != nil || w.Code != http.StatusOK {
		t.Fatalf("failed to issue enrollment offer: %d (%v)", w.Code, err)
	}
	_, signer, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	enrolled, err := auraguard.EnrollDeviceHTTP(ctx, "https://localhost:"+bundle.Port, bundle.Offer, signer, roots, authority)
	if err != nil {
		t.Fatal(err)
	}
	enrolledHTTP, err := auraguard.NewDeviceHTTP("https://localhost:"+strconv.Itoa(httpsAddress.Addr.(*net.TCPAddr).Port), otherToken, auraguard.PublicKeyPin(serverLeaf), enrolled, roots)
	if err != nil {
		t.Fatal(err)
	}
	defer enrolledHTTP.Close()
	reply, err := enrolledHTTP.Request(ctx, http.MethodGet, "/api/v1/link/me", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	reply.Body.Close()
	if reply.StatusCode != http.StatusOK {
		t.Fatalf("newly enrolled device received %d", reply.StatusCode)
	}

	t.Run("additional listener and loopback dial retain Guard identity", func(t *testing.T) {
		extra, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		defer extra.Close()
		httpsAddress.ServeOn(extra)
		origin := "https://localhost:" + strconv.Itoa(httpsAddress.Addr.(*net.TCPAddr).Port)
		routed, err := auraguard.NewDeviceHTTP(origin, otherToken, auraguard.PublicKeyPin(serverLeaf), enrolled, roots)
		if err != nil {
			t.Fatal(err)
		}
		defer routed.Close()
		if err = routed.UseLoopbackDial(extra.Addr().String()); err != nil {
			t.Fatal(err)
		}
		response, err := routed.Request(ctx, http.MethodGet, "/api/v1/link/me", nil, nil)
		if err != nil {
			t.Fatal(err)
		}
		response.Body.Close()
		if response.StatusCode != http.StatusOK {
			t.Fatalf("routed protected request: %d", response.StatusCode)
		}
		wrong, err := auraguard.NewDeviceHTTP("https://wrong.example:9443", otherToken, auraguard.PublicKeyPin(serverLeaf), enrolled, roots)
		if err != nil {
			t.Fatal(err)
		}
		defer wrong.Close()
		if err = wrong.UseLoopbackDial(extra.Addr().String()); err != nil {
			t.Fatal(err)
		}
		if response, err = wrong.Request(ctx, http.MethodGet, "/api/v1/link/me", nil, nil); err == nil {
			response.Body.Close()
			t.Fatal("TCP routing bypassed server-name validation")
		}
	})
	persisted, err := os.ReadFile(filepath.Join(dir, "device-links.json"))
	if err != nil {
		t.Fatal(err)
	}
	var boundLinks map[string]string
	enrolledPin := auraguard.PublicKeyPin(enrolled.Leaf)
	if err := json.Unmarshal(persisted, &boundLinks); err != nil || boundLinks[hex.EncodeToString(enrolledPin[:])] != "other-client" {
		t.Fatal("enrollment did not persist its device binding")
	}

	newHTTPClient := func(bearer string) *auraguard.DeviceHTTP {
		t.Helper()
		origin := "https://localhost:" + strconv.Itoa(httpsAddress.Addr.(*net.TCPAddr).Port)
		client, err := auraguard.NewDeviceHTTP(origin, bearer, auraguard.PublicKeyPin(serverLeaf), tls.Certificate{Certificate: [][]byte{deviceLeaf.Raw}, PrivateKey: deviceKey}, roots)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(client.Close)
		return client
	}
	status := func(client *auraguard.DeviceHTTP, path string, want int) {
		t.Helper()
		response, err := client.Request(ctx, http.MethodGet, path, nil, nil)
		if err != nil {
			t.Fatal(err)
		}
		defer response.Body.Close()
		if response.StatusCode != want {
			t.Fatalf("%s returned %d, want %d", path, response.StatusCode, want)
		}
	}
	deviceHTTP := newHTTPClient(token)
	security, err := deviceHTTP.Request(ctx, http.MethodGet, "/api/v1/link/auraguard", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	var details map[string]any
	decodeErr := json.NewDecoder(security.Body).Decode(&details)
	security.Body.Close()
	if decodeErr != nil || security.StatusCode != 200 || details["guard_available"] != true || details["guard_enrolled"] != true {
		t.Fatalf("protected connection details unavailable: %d", security.StatusCode)
	}
	for _, enabled := range []bool{false, true} {
		body := fmt.Sprintf(`{"enabled":%t}`, enabled)
		policy, err := deviceHTTP.Request(ctx, http.MethodPut, "/api/v1/link/auraguard", nil, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		policy.Body.Close()
		if policy.StatusCode != http.StatusOK {
			t.Fatalf("policy toggle: %d", policy.StatusCode)
		}
		want := http.StatusNoContent
		if enabled {
			want = http.StatusUpgradeRequired
		}
		if w := send(ordinary, http.MethodGet, "/api/v1/link/me", "192.0.2.10:4000", "core", "", "Authorization", "Bearer "+token); w.Code != want {
			t.Fatalf("ordinary connection after toggle: %d", w.Code)
		}
		if httpsAddress.RequiresGuard(deviceID) != enabled {
			t.Fatal("guard policy did not change")
		}
	}
	renewed, err := deviceHTTP.RenewCertificate(ctx, tls.Certificate{Certificate: [][]byte{deviceLeaf.Raw}, PrivateKey: deviceKey}, authority)
	if err != nil {
		t.Fatal(err)
	}
	renewedClient, err := auraguard.NewDeviceHTTP("https://localhost:"+strconv.Itoa(httpsAddress.Addr.(*net.TCPAddr).Port), token, auraguard.PublicKeyPin(serverLeaf), renewed, roots)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(renewedClient.Close)
	status(renewedClient, "/api/v1/link/me", http.StatusOK)
	status(newHTTPClient(otherToken), "/api/v1/link/me", http.StatusUnauthorized)
	response, err := deviceHTTP.Request(ctx, http.MethodGet, "/api/v1/profiles", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	var profiles struct{ Profiles []database.UserProfile }
	if err := json.NewDecoder(response.Body).Decode(&profiles); err != nil || response.StatusCode != http.StatusOK ||
		len(profiles.Profiles) != 1 || profiles.Profiles[0].ProfileID != "guard-profile" {
		t.Fatalf("unexpected profile list, status %d: %+v (%v)", response.StatusCode, profiles, err)
	}
	status(deviceHTTP, "/api/v1/link/me", http.StatusOK)
	status(deviceHTTP, "/api/v1/profiles/guard-profile/tmdb_rules", http.StatusOK)
	status(deviceHTTP, "/api/v1/profiles/other-profile/tmdb_rules", http.StatusForbidden)
	status(deviceHTTP, "/api/v1/profiles/%67uard-profile/tmdb_rules", http.StatusNotFound)
	setHomeControl := func(enabled bool) {
		t.Helper()
		if _, err := server.store.Update(func(cfg *config.Config) error {
			dev := cfg.Devices[deviceID]
			dev.CanRemote = enabled
			cfg.Devices[deviceID] = dev
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	}
	setHomeControl(false)
	status(deviceHTTP, "/api/v1/home", http.StatusUnauthorized)
	status(deviceHTTP, "/api/v1/link/devices", http.StatusForbidden)
	setHomeControl(true)
	status(deviceHTTP, "/api/v1/home", http.StatusNoContent)
	status(deviceHTTP, "/api/v1/link/devices", http.StatusOK)
	status(deviceHTTP, "/api/v1/home/events", http.StatusNoContent)
	homeAction, err := deviceHTTP.Request(ctx, http.MethodPost, "/api/v1/home/action", nil, strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	homeAction.Body.Close()
	if homeAction.StatusCode != http.StatusNoContent {
		t.Fatalf("guarded home action: %d", homeAction.StatusCode)
	}
	status(deviceHTTP, "/api/v1/home/config", http.StatusNotFound)
	setHomeControl(false)

	postDevice := func(path string, want int) {
		t.Helper()
		response, err := deviceHTTP.Request(ctx, http.MethodPost, path, nil, strings.NewReader("{}"))
		if err != nil {
			t.Fatal(err)
		}
		response.Body.Close()
		if response.StatusCode != want {
			t.Fatalf("POST %s: %d, want %d", path, response.StatusCode, want)
		}
	}
	setBoxGrants := func(allowed bool) {
		t.Helper()
		if _, err := server.store.Update(func(c *config.Config) error {
			d := c.Devices[deviceID]
			d.CanInvite = allowed
			d.CanMaintain = allowed
			d.Type = "DESKTOP"
			if allowed {
				d.Type = "TV"
			}
			c.Devices[deviceID] = d
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	}
	setBoxGrants(false)
	status(deviceHTTP, "/api/v1/link/maintenance", http.StatusForbidden)
	postDevice("/api/v1/link/invite", http.StatusForbidden)
	postDevice("/api/v1/tailnet/join", http.StatusConflict)
	setBoxGrants(true)
	status(deviceHTTP, "/api/v1/link/maintenance", http.StatusNoContent)
	postDevice("/api/v1/link/invite", http.StatusOK)
	registration, err := deviceHTTP.Request(ctx, http.MethodPost, "/api/v1/link/apps", nil,
		strings.NewReader(`{"device_id":"sibling-amp","application":"auraamp","name":"AuraAmp"}`))
	if err != nil {
		t.Fatal(err)
	}
	var app struct {
		Token      string                  `json:"token"`
		Tag        string                  `json:"tag"`
		GuardOffer liveguard.PairingBundle `json:"guard_offer"`
	}
	err = json.NewDecoder(registration.Body).Decode(&app)
	registration.Body.Close()
	if err != nil || registration.StatusCode != http.StatusCreated || app.Token == "" || app.Token == token || app.Tag != "tag:auraamp" {
		t.Fatalf("sibling registration returned %d (%v)", registration.StatusCode, err)
	}
	_, appKey, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	appIdentity, err := auraguard.EnrollDeviceHTTP(ctx, "https://localhost:"+app.GuardOffer.Port, app.GuardOffer.Offer, appKey, roots, authority)
	if err != nil {
		t.Fatal(err)
	}
	appHTTP, err := auraguard.NewDeviceHTTP("https://localhost:"+strconv.Itoa(httpsAddress.Addr.(*net.TCPAddr).Port), app.Token, auraguard.PublicKeyPin(serverLeaf), appIdentity, roots)
	if err != nil {
		t.Fatal(err)
	}
	defer appHTTP.Close()
	status(appHTTP, "/api/v1/link/me", http.StatusOK)
	setBoxGrants(false)
	status(deviceHTTP, "/api/v1/link/maintenance", http.StatusForbidden)
	postDevice("/api/v1/link/invite", http.StatusForbidden)
	mutation, err := deviceHTTP.Request(ctx, http.MethodPut, "/api/v1/profiles/guard-profile/tmdb_rules", nil, strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	defer mutation.Body.Close()
	if mutation.StatusCode != http.StatusForbidden {
		t.Fatalf("unexpected mutation status: %d", mutation.StatusCode)
	}
	setManager := func(enabled bool) {
		t.Helper()
		if _, err := server.store.Update(func(cfg *config.Config) error {
			dev := cfg.Devices[deviceID]
			dev.CanManageProfiles = enabled
			cfg.Devices[deviceID] = dev
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	}
	setManager(true)
	allowedMutation, err := deviceHTTP.Request(ctx, http.MethodPut, "/api/v1/profiles/guard-profile/tmdb_rules", nil, strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	allowedMutation.Body.Close()
	if allowedMutation.StatusCode != http.StatusOK {
		t.Fatalf("profile manager denied: %d", allowedMutation.StatusCode)
	}
	setManager(false)
	if _, err := store.MergeAndSave(auraconnect.AuraSnapshot{
		Core:    auraconnect.CoreBundle{Profiles: []auraconnect.AuraProfile{{ID: "guard-profile", Name: "Allowed"}, {ID: "other-profile", Name: "Other"}}, PairedCore: &auraconnect.PairedCoreInfo{ClientPrivateKeyBase64: "private-test-value"}, TrustedPeers: []auraconnect.TrustedPeerDevice{{SharedSecretBase64: "test-peer-secret"}}},
		Modules: map[string]json.RawMessage{"box_archive_other-profile": json.RawMessage(`{"value":"private"}`)},
	}); err != nil {
		t.Fatal(err)
	}
	callSnapshot := func(method, path, body string, want int) *http.Response {
		t.Helper()
		response, err := deviceHTTP.Request(ctx, method, path, nil, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = response.Body.Close() })
		if response.StatusCode != want {
			t.Fatalf("%s %s returned %d, want %d", method, path, response.StatusCode, want)
		}
		return response
	}
	callSnapshot(http.MethodPost, "/api/auraconnect/snapshot", `{"modules":{"box_archive_other-profile":{"value":"blocked"}}}`, http.StatusForbidden)
	saved := callSnapshot(http.MethodPost, "/api/auraconnect/snapshot", `{"sourceDeviceId":"other-client","modules":{"box_archive_guard-profile":{"value":"allowed"}}}`, http.StatusOK)
	var scoped auraconnect.AuraSnapshot
	if err := json.NewDecoder(saved.Body).Decode(&scoped); err != nil {
		t.Fatal(err)
	}
	if len(scoped.Core.Profiles) != 1 || scoped.Core.Profiles[0].ID != "guard-profile" || scoped.Core.PairedCore != nil ||
		len(scoped.Core.TrustedPeers) != 0 || len(scoped.Modules) != 1 || scoped.Modules["box_archive_guard-profile"] == nil {
		t.Fatalf("invalid scoped snapshot: %+v", scoped)
	}
	persistedSync, err := store.GetSnapshot()
	if err != nil || persistedSync.SourceDeviceID != deviceID {
		t.Fatalf("snapshot sender was not bound to device: %v", err)
	}
	callSnapshot(http.MethodGet, "/api/auraconnect/stream?deviceId=other-client", "", http.StatusForbidden)
	streamCtx, cancelStream := context.WithTimeout(ctx, 3*time.Second)
	defer cancelStream()
	validStream, err := deviceHTTP.Request(streamCtx, http.MethodGet, "/api/auraconnect/stream?deviceId="+deviceID, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer validStream.Body.Close()
	if validStream.StatusCode != http.StatusOK {
		t.Fatalf("stream returned %d", validStream.StatusCode)
	}
	for server.AuraConnect.ConnectedCount() == 0 && streamCtx.Err() == nil {
		time.Sleep(5 * time.Millisecond)
	}
	server.AuraConnect.Broadcast(auraconnect.Envelope{Module: "sync", Action: "snapshotUpdated", Payload: json.RawMessage(`{"untrusted":"wrong"}`)})
	reader := bufio.NewReader(validStream.Body)
	line, err := reader.ReadString('\n')
	if err != nil || !strings.Contains(line, "box_archive_guard-profile") ||
		strings.Contains(line, "box_archive_other-profile") || strings.Contains(line, "untrusted") {
		t.Fatalf("unexpected protected snapshot event: %q (%v)", line, err)
	}
	if _, err := reader.ReadString('\n'); err != nil {
		t.Fatal(err)
	}
	dispatch := func(body string, expected int) {
		t.Helper()
		res, err := enrolledHTTP.Request(ctx, http.MethodPost, "/api/auraconnect/dispatch", nil, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		if res.StatusCode != expected {
			t.Fatalf("dispatch returned %d, want %d", res.StatusCode, expected)
		}
	}
	const progress = `{"senderId":"fake-device","targetId":"core","module":"media","action":"progress","payload":{"profileId":"guard-profile","mediaId":"episode-one","positionMs":4200,"unknown":"omitted"}}`
	dispatch(progress, http.StatusForbidden)
	if _, err := server.store.Update(func(cfg *config.Config) error {
		device := cfg.Devices["other-client"]
		device.SyncProfiles = []string{"guard-profile"}
		cfg.Devices["other-client"] = device
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	dispatch(strings.Replace(progress, `"action":"progress"`, `"action":"cast"`, 1), http.StatusForbidden)
	dispatch(progress, http.StatusAccepted)
	line, err = reader.ReadString('\n')
	if err != nil || !strings.Contains(line, `"senderId":"other-client"`) ||
		!strings.Contains(line, `"positionMs":4200`) || strings.Contains(line, "fake-device") || strings.Contains(line, "unknown") {
		t.Fatalf("unexpected protected progress event: %q (%v)", line, err)
	}

	remoteCtx, cancelRemote := context.WithTimeout(ctx, 3*time.Second)
	defer cancelRemote()
	remoteStream, err := deviceHTTP.Request(remoteCtx, http.MethodGet, "/api/v1/remote/stream", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer remoteStream.Body.Close()
	if remoteStream.StatusCode != http.StatusOK {
		t.Fatalf("remote stream returned %d", remoteStream.StatusCode)
	}
	setRemote := func(allow bool) {
		t.Helper()
		if _, err := server.store.Update(func(cfg *config.Config) error {
			device := cfg.Devices["other-client"]
			device.CanRemote = allow
			cfg.Devices["other-client"] = device
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	}
	command := func(want int) {
		t.Helper()
		input := strings.NewReader(`{"type":"REMOTE_COMMAND","sender_device_id":"fake-device","target_device_id":"guard-client","action":"PAUSE"}`)
		result, err := enrolledHTTP.Request(remoteCtx, http.MethodPost, "/api/v1/remote/command", nil, input)
		if err != nil {
			t.Fatal(err)
		}
		defer result.Body.Close()
		if result.StatusCode != want {
			t.Fatalf("remote command %d, want %d", result.StatusCode, want)
		}
	}
	setRemote(false)
	command(http.StatusForbidden)
	setRemote(true)
	command(http.StatusOK)
	line, err = bufio.NewReader(remoteStream.Body).ReadString('\n')
	if err != nil || !strings.Contains(line, `"sender_device_id":"other-client"`) || !strings.Contains(line, `"action":"PAUSE"`) {
		t.Fatalf("unexpected remote command: %q (%v)", line, err)
	}
	remoteStream.Body.Close()

	unpaired, err := enrolledHTTP.Request(ctx, http.MethodDelete, "/api/v1/link/me", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	unpaired.Body.Close()
	if unpaired.StatusCode != http.StatusNoContent || server.GuardDeviceExists("other-client") {
		t.Fatalf("device self-revocation returned %d or left its token active", unpaired.StatusCode)
	}

	deadline := time.Now().Add(time.Second)
	for httpsAddress.RequiresGuard("other-client") && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if httpsAddress.RequiresGuard("other-client") {
		t.Fatal("certificate revocation did not finish")
	}
	freshToken := pair("other-client")
	if w := send(ordinary, http.MethodGet, "/api/v1/link/me", "192.0.2.10:4000", "core", "", "Authorization", "Bearer "+freshToken); w.Code != http.StatusNoContent {
		t.Fatalf("fresh pairing was blocked by its revoked certificate: %d", w.Code)
	}

	validStream.Body.Close()

	if _, err := server.store.Update(func(cfg *config.Config) error { cfg.MediaManager.Enabled = true; return nil }); err != nil {
		t.Fatal(err)
	}
	status(deviceHTTP, "/api/v1/media/movies", http.StatusNoContent)
	status(deviceHTTP, "/api/v1/media/movies?profile=other-profile", http.StatusForbidden)
	streamPath := "/api/v1/media/stream/range-test"
	view := mediaView{who: mediaWho{dev: config.Device{ID: deviceID}}, guardedProfile: "guard-profile",
		guardedSecret: signurl.Secret(server.store), guardedExpiry: time.Now().Add(time.Hour).Unix()}
	signedPath := view.url(streamPath)
	status(deviceHTTP, streamPath, http.StatusForbidden)
	status(deviceHTTP, strings.Replace(signedPath, "range-test", "another-id", 1), http.StatusForbidden)
	status(newHTTPClient(otherToken), signedPath, http.StatusUnauthorized)
	part, err := deviceHTTP.Request(ctx, http.MethodGet, signedPath, http.Header{"Range": []string{"bytes=2-4"}}, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer part.Body.Close()
	data, err := io.ReadAll(part.Body)
	if err != nil || part.StatusCode != http.StatusPartialContent || string(data) != "234" {
		t.Fatalf("unexpected protected range: %d %q (%v)", part.StatusCode, data, err)
	}

	lease := part.Header.Get("X-Aura-Media-Lease")
	if lease == "" {
		t.Fatal("protected stream did not issue a private continuation")
	}
	view.guardedExpiry = time.Now().Add(-time.Minute).Unix()
	expiredPath := view.url(streamPath)
	status(deviceHTTP, expiredPath, http.StatusForbidden)
	resumed, err := deviceHTTP.Request(ctx, http.MethodGet, expiredPath, http.Header{"Range": {"bytes=5-7"}, "X-Aura-Media-Lease": {lease}}, nil)
	if err != nil {
		t.Fatal(err)
	}
	resumedData, err := io.ReadAll(resumed.Body)
	resumed.Body.Close()
	if err != nil || resumed.StatusCode != http.StatusPartialContent || string(resumedData) != "567" || resumed.Header.Get("X-Aura-Media-Lease") != lease {
		t.Fatalf("continuation failed or extended its lifetime: %d %q %v", resumed.StatusCode, resumedData, err)
	}
	if _, err := server.store.Update(func(c *config.Config) error {
		d := c.Devices[deviceID]
		d.CanStream = false
		c.Devices[deviceID] = d
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	denied, err := deviceHTTP.Request(ctx, http.MethodGet, expiredPath, http.Header{"X-Aura-Media-Lease": {lease}}, nil)
	if err != nil {
		t.Fatal(err)
	}
	denied.Body.Close()
	if denied.StatusCode != http.StatusForbidden {
		t.Fatal("continuation ignored revoked stream permission")
	}

	status(deviceHTTP, "/api/v1/media/admin", http.StatusNotFound)

	status(deviceHTTP, "/api/auraconnect/hello", http.StatusOK)
	status(deviceHTTP, "/api/v1/settings", http.StatusNotFound)
	status(newHTTPClient(otherToken), "/api/v1/profiles", http.StatusUnauthorized)
	_, err = server.store.Update(func(cfg *config.Config) error {
		device := cfg.Devices[deviceID]
		device.TokenHash = ""
		cfg.Devices[deviceID] = device
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	status(deviceHTTP, "/api/v1/profiles", http.StatusUnauthorized)
	if _, err := c.Exchange(request("core.hello", token)); err == nil {
		t.Fatal("accepted a revoked token on an open connection")
	}
	// Once revoked, the certificate itself must fail even if an HTTP
	// request could otherwise present the original device token.
	if err := httpsAddress.RevokeDevice(deviceID); err != nil {
		t.Fatal(err)
	}
	if reply, err := deviceHTTP.Request(ctx, http.MethodGet, "/api/v1/link/me", nil, nil); err == nil {
		reply.Body.Close()
		t.Fatal("revoked certificate could still establish a device HTTPS connection")
	}

}

func TestAuraGuardHTTPSPairingClient(t *testing.T) {
	server, serverKey := pilotIdentity(t, "localhost", x509.ExtKeyUsageServerAuth)
	authority, authorityKey := pilotIdentity(t, "device-ca", 0)
	registry := &auraguard.DeviceRegistry{}
	pairing, offer, err := auraguard.BeginQRPairing(auraguard.PublicKeyPin(server), registry)
	if err != nil {
		t.Fatal(err)
	}
	config, err := auraguard.PairingServerTLS(tls.Certificate{Certificate: [][]byte{server.Raw}, PrivateKey: serverKey})
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /pair", func(w http.ResponseWriter, r *http.Request) {
		var proof auraguard.PairingProof
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&proof); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		der, err := pairing.ClaimCertificate(*r.TLS, proof, authority, authorityKey)
		if err != nil {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		w.Header().Set("Content-Type", "application/pkix-cert")
		_, _ = w.Write(der)
	})
	listener := httptest.NewUnstartedServer(mux)
	listener.TLS = config
	listener.StartTLS()
	defer listener.Close()
	roots := x509.NewCertPool()
	roots.AddCert(server)
	origin := "https://localhost:" + strconv.Itoa(listener.Listener.Addr().(*net.TCPAddr).Port)
	_, signer, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	wrong := offer
	wrong.ServerPin[0] ^= 1
	if _, err := auraguard.EnrollDeviceHTTP(t.Context(), origin, wrong, signer, roots, authority); err == nil {
		t.Fatal("pairing accepted incorrect server fingerprint")
	}
	certificate, err := auraguard.EnrollDeviceHTTP(t.Context(), origin, offer, signer, roots, authority)
	if err != nil {
		t.Fatal(err)
	}
	if err := registry.Authorize(certificate.Leaf); err != nil {
		t.Fatal(err)
	}
	if _, err := auraguard.EnrollDeviceHTTP(t.Context(), origin, offer, signer, roots, authority); err == nil {
		t.Fatal("pairing offer was reused")
	}
}

func pilotIdentity(t *testing.T, host string, usage x509.ExtKeyUsage, issuer ...tls.Certificate) (*x509.Certificate, ed25519.PrivateKey) {
	t.Helper()
	pub, key, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	template := &x509.Certificate{
		SerialNumber: big.NewInt(1), DNSNames: []string{host},
		NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{usage},
	}
	parent := template
	var signer any = key
	if usage == 0 {
		template.IsCA = true
		template.BasicConstraintsValid = true
		template.KeyUsage |= x509.KeyUsageCertSign
		template.ExtKeyUsage = nil
		template.NotAfter = now.Add(48 * time.Hour)
	} else if len(issuer) == 1 {
		parent, signer = issuer[0].Leaf, issuer[0].PrivateKey
	}
	der, err := x509.CreateCertificate(rand.Reader, template, parent, pub, signer)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return cert, key
}
