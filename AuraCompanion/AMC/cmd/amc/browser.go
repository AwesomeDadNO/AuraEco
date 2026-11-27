package main

import (
	"log"
	"os"
	"os/exec"
	"runtime"
)

// openBrowser shows url in the default browser. "auto" opens it unless AMC
// runs as a service or without a screen: under systemd, on Linux without a
// display, or when AMC_NO_BROWSER is set.
func openBrowser(url, mode string) {
	switch mode {
	case "never", "false", "no":
		return
	case "auto":
		if os.Getenv("AMC_NO_BROWSER") != "" || os.Getenv("INVOCATION_ID") != "" {
			return
		}
		if runtime.GOOS != "windows" && runtime.GOOS != "darwin" &&
			os.Getenv("DISPLAY") == "" && os.Getenv("WAYLAND_DISPLAY") == "" {
			return
		}
	}
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
	case "darwin":
		cmd = exec.Command("open", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	if err := cmd.Start(); err != nil {
		log.Printf("Åpne %s i nettleseren (fikk ikke åpnet den selv: %v)", url, err)
		return
	}
	go cmd.Wait()
}

// consoleWindow reports whether AMC has a window of its own that closes when
// it exits (Windows, started by a double-click), so errors wait for Enter.
func consoleWindow() bool { return runtime.GOOS == "windows" }
