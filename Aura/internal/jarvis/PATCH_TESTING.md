# Jarvis patch-testing boundaries

Patch validation runs only in a disposable copy. The conversation model has a separate transport and only accepts literal loopback URLs; the collector for threat data must remain a separate process.

## Current platforms

- macOS uses `sandbox-exec`: writes are limited to the temporary review area, network access is denied except loopback, and dependency downloads are disabled. This supports tests that start local test servers.
- Linux uses Bubblewrap with an unshared network namespace and a read-only root view; only the review area is writable. Tests that require network sockets are not supported by this profile.
- Windows patch testing is disabled. `isolatedCommand` fails closed on Windows.

The test runner also sets a 90-second Go test timeout, a 180-second CPU limit, two Go workers, a 768 MiB Go runtime memory limit, a 512 MiB per-file write limit, and a 64 KiB captured-output limit. The Go memory limit is a runtime limit, not an operating-system hard cap.

## Windows variant required before enabling

Use a disposable Windows Sandbox session with networking disabled, the source tree mapped read-only, and a fresh writable work directory inside the sandbox. Preinstall the pinned Go toolchain and dependency cache; run with module and toolchain downloads disabled. Set a sandbox memory ceiling and place the process tree in a Job Object with CPU, process-count, and memory limits plus kill-on-close behavior. Export only the generated diff and bounded test log after the sandbox exits.

The no-network Windows Sandbox profile cannot be assumed to support loopback test servers. Keep socket-dependent patch tests disabled there until a separate Windows Filtering Platform or AppContainer profile proves that only loopback is reachable and public, private-LAN, and metadata addresses are blocked. Do not silently enable general networking to make tests pass.

Before enabling Windows patch tests, add automated checks that verify: the source mapping is read-only; reparse points cannot escape the work directory; DNS and external TCP fail; loopback behavior matches the selected profile; child processes are contained; CPU/memory/time limits terminate runaway tests; and the exported diff is hash-bound to the reviewed source. If any isolation prerequisite is missing, return an unavailable error and keep the patch pending.

References: [Windows Sandbox configuration](https://learn.microsoft.com/en-us/windows/security/application-security/application-isolation/windows-sandbox/windows-sandbox-configure-using-wsb-file), [Windows Sandbox overview](https://learn.microsoft.com/en-us/windows/security/threat-protection/windows-sandbox/windows-sandbox-overview), and [Windows Job Objects](https://learn.microsoft.com/en-us/windows/win32/procthread/job-objects).
