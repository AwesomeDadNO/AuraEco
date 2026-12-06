//go:build linux

package main

// Android app UIDs cannot enumerate interfaces with NETLINK_ROUTE. This upstream
// feature supplies the supported non-root fallback and Android DNS/CA integration.
import _ "tailscale.com/feature/androidbin"
