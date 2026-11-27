package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"syscall"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraSync/internal/api"
	"github.com/AwesomeDadNO/AuraSystem/AuraSync/internal/store"
)

func main() {
	listen := env("AURASYNC_LISTEN", "127.0.0.1:47200")
	dbPath := env("AURASYNC_DB", "./data/aurasync.db")
	tokens := map[string]string{}
	if err := json.Unmarshal([]byte(os.Getenv("AURASYNC_TOKENS")), &tokens); err != nil || len(tokens) == 0 {
		log.Fatal("AURASYNC_TOKENS must be a JSON object mapping bearer tokens to profile IDs")
	}
	if err := validateTokens(tokens); err != nil {
		log.Fatal(err)
	}

	cert, key := os.Getenv("AURASYNC_TLS_CERT"), os.Getenv("AURASYNC_TLS_KEY")
	if (cert == "") != (key == "") {
		log.Fatal("AURASYNC_TLS_CERT and AURASYNC_TLS_KEY must be configured together")
	}
	host, _, err := net.SplitHostPort(listen)
	if err != nil {
		log.Fatalf("invalid AURASYNC_LISTEN: %v", err)
	}
	if !isLoopback(host) && cert == "" {
		log.Fatal("TLS certificate and key are required when AuraSync listens beyond loopback")
	}

	if err := os.MkdirAll(filepath.Dir(dbPath), 0o700); err != nil {
		log.Fatalf("create data directory: %v", err)
	}
	db, err := store.Open(dbPath)
	if err != nil {
		log.Fatalf("open AuraSync database: %v", err)
	}
	defer db.Close()

	server := &http.Server{
		Addr:              listen,
		Handler:           api.New(db, tokens),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      20 * time.Second,
		IdleTimeout:       60 * time.Second,
		MaxHeaderBytes:    16 * 1024,
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()

	log.Printf("AuraSync listening on %s", listen)
	if cert != "" {
		err = server.ListenAndServeTLS(cert, key)
	} else {
		err = server.ListenAndServe()
	}
	if err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}

func validateTokens(tokens map[string]string) error {
	for token, profile := range tokens {
		if len(token) < 32 || strings.ContainsAny(token, "\r\n") {
			return errors.New("AuraSync bearer tokens must be at least 32 characters")
		}
		if profile == "" || len(profile) > 128 || !profileID.MatchString(profile) || profile == "guest" {
			return errors.New("AuraSync profile IDs must be valid non-guest IDs")
		}
	}
	return nil
}

func isLoopback(host string) bool {
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(strings.Trim(host, "[]"))
	return ip != nil && ip.IsLoopback()
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

var profileID = regexp.MustCompile(`^[A-Za-z0-9._:-]{1,128}$`)
