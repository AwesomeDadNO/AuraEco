//go:build darwin || freebsd

package network

import "syscall"

const soReusePort = syscall.SO_REUSEPORT
