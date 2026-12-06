// Command jarvis-intel performs one explicit update from Jarvis' fixed public
// advisory sources. It is not started by the conversation or web services.
package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvisintel"
	_ "github.com/glebarez/go-sqlite"
)

func main() {
	data := flag.String("data", "", "Aura data directory containing assistant.sqlite")
	flag.Parse()
	if *data == "" {
		fmt.Fprintln(os.Stderr, "--data is required")
		os.Exit(2)
	}
	db, err := openIntelDB(*data)
	if err != nil {
		fatal(err)
	}
	defer db.Close()
	store, err := jarvisintel.NewStore(db)
	if err != nil {
		fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	results, err := jarvisintel.NewCollector(store).Collect(ctx)
	if err != nil {
		fatal(err)
	}
	if err := json.NewEncoder(os.Stdout).Encode(results); err != nil {
		fatal(err)
	}
}

func openIntelDB(data string) (*sql.DB, error) {
	if err := os.MkdirAll(data, 0700); err != nil {
		return nil, err
	}
	if err := auraguard.ProtectPrivateDirectory(data); err != nil {
		return nil, err
	}
	path := filepath.Join(data, "assistant.sqlite")
	if info, err := os.Lstat(path); err == nil {
		if !info.Mode().IsRegular() || auraguard.PrivatePath(path, info) != nil {
			return nil, fmt.Errorf("Jarvis database permissions are unsafe")
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	} else {
		file, err := os.OpenFile(path, os.O_CREATE|os.O_RDWR, 0600)
		if err != nil {
			return nil, err
		}
		if err := file.Close(); err != nil {
			return nil, err
		}
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	return db, nil
}

func fatal(err error) { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
