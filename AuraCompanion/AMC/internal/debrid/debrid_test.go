package debrid

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func fake(t *testing.T, routes map[string]http.HandlerFunc) string {
	t.Helper()
	mux := http.NewServeMux()
	for p, h := range routes {
		mux.HandleFunc(p, h)
	}
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return srv.URL
}

var ctx = context.Background()

// Response bodies below are copied from the real services' pending/start replies.

func TestTorbox(t *testing.T) {
	polls := 0
	base := fake(t, map[string]http.HandlerFunc{
		"GET /v1/api/user/auth/device/start": func(w http.ResponseWriter, r *http.Request) {
			fmt.Fprint(w, `{"success":true,"error":null,"detail":"ok","data":{"device_code":"DEV","code":"119712","interval":5,"expires_in":600,"verification_url":"https://torbox.app/oauth/device?app=AMC","verification_url_complete":"https://torbox.app/oauth/device?app=AMC&code=119712"}}`)
		},
		"POST /v1/api/user/auth/device/token": func(w http.ResponseWriter, r *http.Request) {
			polls++
			if polls == 1 {
				w.WriteHeader(400)
				fmt.Fprint(w, `{"success":false,"error":"DEVICE_CODE_NOT_USED","detail":"wait","data":null}`)
				return
			}
			fmt.Fprint(w, `{"success":true,"error":null,"detail":"ok","data":{"access_token":"TBKEY","token_type":"bearer"}}`)
		},
		"GET /v1/api/user/me": func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("Authorization") != "Bearer TBKEY" {
				w.WriteHeader(403)
				fmt.Fprint(w, `{"success":false,"error":"BAD_TOKEN","detail":"no"}`)
				return
			}
			fmt.Fprint(w, `{"success":true,"data":{"email":"a@b.c","plan":2,"premium_expires_at":"2027-01-02T03:04:05Z"}}`)
		},
	})
	tb := &Torbox{BaseURL: base, HTTP: http.DefaultClient}
	pin, err := tb.StartPin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if pin.UserCode != "119712" || pin.DirectURL == "" || pin.Interval != 5*time.Second {
		t.Fatalf("pin %+v", pin)
	}
	if _, err := tb.PollPin(ctx, pin); !errors.Is(err, ErrPending) {
		t.Fatalf("first poll: %v", err)
	}
	creds, err := tb.PollPin(ctx, pin)
	if err != nil || creds.Token != "TBKEY" {
		t.Fatalf("creds %+v %v", creds, err)
	}
	acc, err := tb.Account(ctx, creds)
	if err != nil || acc.Name != "a@b.c" || !acc.Premium || acc.PremiumUntil.Year() != 2027 {
		t.Fatalf("acc %+v %v", acc, err)
	}
}

func TestTorboxExpired(t *testing.T) {
	base := fake(t, map[string]http.HandlerFunc{
		"POST /v1/api/user/auth/device/token": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(404)
			fmt.Fprint(w, `{"success":false,"error":"ITEM_NOT_FOUND","detail":"expired","data":null}`)
		},
	})
	tb := &Torbox{BaseURL: base, HTTP: http.DefaultClient}
	if _, err := tb.PollPin(ctx, &Pin{state: map[string]string{}}); !errors.Is(err, ErrExpired) {
		t.Fatalf("err = %v", err)
	}
}

func TestRealDebrid(t *testing.T) {
	approved := false
	refreshed := false
	base := fake(t, map[string]http.HandlerFunc{
		"GET /oauth/v2/device/code": func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Query().Get("client_id") != RealDebridOpenSourceClientID || r.URL.Query().Get("new_credentials") != "yes" {
				t.Errorf("query %s", r.URL.RawQuery)
			}
			fmt.Fprint(w, `{"device_code":"DEV","user_code":"NAFGUCTT","interval":5,"expires_in":900,"verification_url":"https://real-debrid.com/device","direct_verification_url":"https://real-debrid.com/authorize?x"}`)
		},
		"GET /oauth/v2/device/credentials": func(w http.ResponseWriter, r *http.Request) {
			if !approved {
				w.WriteHeader(403)
				fmt.Fprint(w, `{"error":null,"error_code":null}`)
				return
			}
			fmt.Fprint(w, `{"client_id":"CID","client_secret":"SEC"}`)
		},
		"POST /oauth/v2/token": func(w http.ResponseWriter, r *http.Request) {
			r.ParseForm()
			if r.Form.Get("client_id") != "CID" || r.Form.Get("client_secret") != "SEC" || r.Form.Get("grant_type") != rdDeviceGrant {
				t.Errorf("form %v", r.Form)
			}
			switch r.Form.Get("code") {
			case "DEV":
				fmt.Fprint(w, `{"access_token":"AT1","expires_in":60,"token_type":"Bearer","refresh_token":"RT1"}`)
			case "RT1":
				refreshed = true
				fmt.Fprint(w, `{"access_token":"AT2","expires_in":3600,"token_type":"Bearer","refresh_token":"RT2"}`)
			default:
				w.WriteHeader(400)
				fmt.Fprint(w, `{"error":"bad_code","error_code":1}`)
			}
		},
		"GET /rest/1.0/user": func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("Authorization") != "Bearer AT2" {
				w.WriteHeader(401)
				fmt.Fprint(w, `{"error":"bad_token","error_code":8}`)
				return
			}
			fmt.Fprint(w, `{"username":"rduser","type":"premium","expiration":"2027-06-06T04:42:42.000Z"}`)
		},
	})
	rd := &RealDebrid{BaseURL: base, HTTP: http.DefaultClient}
	pin, err := rd.StartPin(ctx)
	if err != nil || pin.UserCode != "NAFGUCTT" {
		t.Fatalf("pin %+v %v", pin, err)
	}
	if _, err := rd.PollPin(ctx, pin); !errors.Is(err, ErrPending) {
		t.Fatalf("pending: %v", err)
	}
	approved = true
	creds, err := rd.PollPin(ctx, pin)
	if err != nil || creds.Token != "AT1" || creds.RefreshToken != "RT1" || creds.ClientID != "CID" {
		t.Fatalf("creds %+v %v", creds, err)
	}
	// AT1 expires in 60s, inside the refresh margin.
	changed, err := rd.Refresh(ctx, creds)
	if err != nil || !changed || !refreshed || creds.Token != "AT2" {
		t.Fatalf("refresh changed=%v err=%v creds=%+v", changed, err, creds)
	}
	if changed, _ := rd.Refresh(ctx, creds); changed {
		t.Fatal("refreshed a fresh token")
	}
	acc, err := rd.Account(ctx, creds)
	if err != nil || acc.Name != "rduser" || !acc.Premium || acc.PremiumUntil.Year() != 2027 {
		t.Fatalf("acc %+v %v", acc, err)
	}
}

func TestRealDebridExpiredPin(t *testing.T) {
	rd := &RealDebrid{BaseURL: "http://unused", HTTP: http.DefaultClient}
	if _, err := rd.PollPin(ctx, &Pin{ExpiresAt: time.Now().Add(-time.Second)}); !errors.Is(err, ErrExpired) {
		t.Fatalf("err = %v", err)
	}
}

func TestAllDebrid(t *testing.T) {
	activated := false
	base := fake(t, map[string]http.HandlerFunc{
		"GET /v4.1/pin/get": func(w http.ResponseWriter, r *http.Request) {
			fmt.Fprint(w, `{"status":"success","data":{"pin":"PT5G","check":"CHK","expires_in":600,"user_url":"https://alldebrid.com/pin/?pin=PT5G","base_url":"https://alldebrid.com/pin/"}}`)
		},
		"POST /v4/pin/check": func(w http.ResponseWriter, r *http.Request) {
			r.ParseForm()
			if r.Form.Get("pin") != "PT5G" || r.Form.Get("check") != "CHK" {
				fmt.Fprint(w, `{"status":"error","error":{"code":"PIN_INVALID","message":"The pin is invalid"}}`)
				return
			}
			if !activated {
				fmt.Fprint(w, `{"status":"success","data":{"activated":false,"expires_in":592}}`)
				return
			}
			fmt.Fprint(w, `{"status":"success","data":{"activated":true,"expires_in":500,"apikey":"ADKEY"}}`)
		},
		"GET /v4/user": func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("Authorization") != "Bearer ADKEY" {
				fmt.Fprint(w, `{"status":"error","error":{"code":"AUTH_BAD_APIKEY","message":"bad"}}`)
				return
			}
			fmt.Fprint(w, `{"status":"success","data":{"user":{"username":"aduser","isPremium":true,"premiumUntil":1830000000}}}`)
		},
	})
	ad := &AllDebrid{BaseURL: base, HTTP: http.DefaultClient}
	pin, err := ad.StartPin(ctx)
	if err != nil || pin.UserCode != "PT5G" || pin.VerifyURL != "https://alldebrid.com/pin/" {
		t.Fatalf("pin %+v %v", pin, err)
	}
	if _, err := ad.PollPin(ctx, pin); !errors.Is(err, ErrPending) {
		t.Fatalf("pending: %v", err)
	}
	activated = true
	creds, err := ad.PollPin(ctx, pin)
	if err != nil || creds.Token != "ADKEY" {
		t.Fatalf("creds %+v %v", creds, err)
	}
	acc, err := ad.Account(ctx, creds)
	if err != nil || acc.Name != "aduser" || !acc.Premium || acc.PremiumUntil.IsZero() {
		t.Fatalf("acc %+v %v", acc, err)
	}
	if _, err := ad.Account(ctx, &Credentials{Token: "bad"}); err == nil {
		t.Fatal("bad key accepted")
	}
	pin.state["pin"] = "XXXX"
	if _, err := ad.PollPin(ctx, pin); !errors.Is(err, ErrExpired) {
		t.Fatalf("invalid pin: %v", err)
	}
}
