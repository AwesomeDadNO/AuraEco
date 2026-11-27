//go:build linux

package link

// soReusePort is SO_REUSEPORT. Go's syscall package does not name it on
// Linux; 15 is its value on x86, ARM and ARM64 (asm-generic/socket.h).
const soReusePort = 0xf
