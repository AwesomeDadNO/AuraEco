//go:build darwin || freebsd

package link

import "syscall"

const soReusePort = syscall.SO_REUSEPORT
