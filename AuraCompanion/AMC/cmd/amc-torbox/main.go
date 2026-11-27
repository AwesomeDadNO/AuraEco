// amc-torbox is the first AMC building block: it authenticates against
// TorBox, queues a magnet link, and polls until the files are ready.
//
//	TORBOX_API_KEY=... amc-torbox [flags] "magnet:?xt=urn:btih:..."
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/torbox"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "error:", err)
		os.Exit(1)
	}
}

func run() error {
	var (
		interval   = flag.Duration("interval", 5*time.Second, "poll interval")
		timeout    = flag.Duration("timeout", 30*time.Minute, "give up after this long")
		onlyCached = flag.Bool("only-cached", false, "fail instead of downloading if TorBox has not cached the torrent")
		torrentID  = flag.Int64("id", 0, "poll an existing torrent id instead of adding a magnet")
		linkFile   = flag.Int64("link", -1, "when ready, print a download link for this file id")
	)
	flag.Usage = func() {
		fmt.Fprintf(os.Stderr, "usage: TORBOX_API_KEY=... %s [flags] <magnet>\n", os.Args[0])
		flag.PrintDefaults()
	}
	flag.Parse()

	client, err := torbox.New(os.Getenv("TORBOX_API_KEY"))
	if err != nil {
		return errors.New("set TORBOX_API_KEY to your TorBox API key")
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, *timeout)
	defer cancel()

	// 1. Authenticate.
	me, err := client.Me(ctx)
	if err != nil {
		return fmt.Errorf("authentication failed: %w", err)
	}
	fmt.Printf("authenticated (account %d, plan %d)\n", me.ID, me.Plan)

	// 2. Queue the magnet.
	id := *torrentID
	if id == 0 {
		if flag.NArg() != 1 {
			flag.Usage()
			return errors.New("expected exactly one magnet link (or -id)")
		}
		created, err := client.CreateTorrent(ctx, flag.Arg(0), torbox.CreateOptions{OnlyIfCached: *onlyCached})
		if err != nil {
			return err
		}
		if created.TorrentID == 0 {
			return fmt.Errorf("TorBox queued the torrent (queued_id %d) because all active slots are in use; try again later", created.QueuedID)
		}
		id = created.TorrentID
		fmt.Printf("added torrent %d (hash %s)\n", id, created.Hash)
	}

	// 3. Poll until ready.
	last := ""
	t, err := client.WaitUntilReady(ctx, id, *interval, func(t *torbox.Torrent) {
		line := fmt.Sprintf("%-12s %5.1f%%  %s/s  seeds %d", t.State, t.Progress*100, humanBytes(t.DownloadSpeed), t.Seeds)
		if line != last {
			fmt.Println(line)
			last = line
		}
	})
	if err != nil {
		return err
	}

	fmt.Printf("\nready: %s (%s, %d files)\n", t.Name, humanBytes(t.Size), len(t.Files))
	for _, f := range t.Files {
		fmt.Printf("  [%d] %s  %s  %s\n", f.ID, f.ShortName, humanBytes(f.Size), f.MimeType)
	}

	if *linkFile >= 0 {
		link, err := client.DownloadLink(ctx, t.ID, *linkFile)
		if err != nil {
			return err
		}
		fmt.Println("\n" + link)
	}
	return nil
}

func humanBytes(n int64) string {
	const unit = 1024
	if n < unit {
		return fmt.Sprintf("%d B", n)
	}
	div, exp := int64(unit), 0
	for m := n / unit; m >= unit; m /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.1f %ciB", float64(n)/float64(div), "KMGT"[exp])
}
