# AuraGuard in AuraCore

AuraCore includes the mutually authenticated AuraGuard HTTPS transport. The
application routes retain their current device and profile permissions; the
transport does not grant administrator access. Enrolled devices cannot fall
back to the previous device API.

Start the listeners with explicit private bind addresses:

```
-auraguard-https-addr 192.168.10.2:19446
-auraguard-pair-addr 192.168.10.2:19447
```

The optional `-auraguard-dir` defaults to `auraguard` beside the configuration.
Core provisions a private device CA, server identity and revocation registry.
Private identity files are sealed by the Core vault. The legacy record-protocol
smoke listener remains separately opt-in and loopback-only.

An administrator selects an existing paired device and creates a one-use
AuraGuard offer. AuraBox accepts that offer in its Core connection settings.
The offered server identity is pinned; a new hardware-backed client key is
registered without exporting its private key. Failed enrollment never switches
to the legacy transport. Re-enrollment after revocation creates a fresh key.

## AuraBox routes

The guarded API supports profile reads/management, scoped snapshots and events,
media catalog/streams/subtitles/artwork, the existing home controls, device
invites, Tailscale joining, and explicitly granted TV maintenance. Remote routes
retain their existing guarded implementation; further remote-app work is deferred.
Photos backup is outside this phase and belongs in AuraPhotos.

Read and write scopes are checked against current grants. Device tokens and
certificates are bound to the same registered device. Removal revokes identities
and closes tracked connections. An admitted client cannot use cookies or a
loopback request to gain administrator privileges.

Media relays use fresh authenticated requests after each 8 MiB and resume at the
last byte after a dropped connection. A private, four-hour continuation proof is
bound to device, profile and resource. It is not put in the player URL. Each
continued request still checks current token, certificate, profile and streaming
rights. The relay rejects mismatched ranges and changed file validators.

## Jarvis

The actual Core host is Go, while `sentinel/` is a standalone Kotlin/JVM module.
Core starts its local worker through inherited pipes, not an HTTP bridge. See
`sentinel/README.md` for its installation layout. `-jarvis-home` or
`AURACORE_JARVIS_HOME` overrides discovery. Core also finds a module beside its
executable or under macOS `Contents/Resources/jarvis`.

The worker starts in `DRY_RUN`, receives AuraGuard events and confirmed pairing
identities, and appears under AuraGuard → Sentinel Jarvis. Stopping Jarvis leaves
AuraGuard active. Missing or failed workers are reported as unavailable, never as
active protection. Browser cancellation cannot terminate the worker.

## Verification and rollout boundaries

The automated checks cover actual Core/JVM startup, pairing/event delivery,
stop behavior, encrypted-memory reopening, API permissions, replay/revocation,
profile isolation, and media range continuation. Hardware-keystore availability
and long playback on each physical client still need device-level verification.
Windows compilation does not prove TPM availability or a Windows Jarvis runtime.
Building an installation directory is not an update to the running application.

The native Jarvis local-payload signer uses Ed25519 plus real ML-DSA-65 with Go
1.27. This is separate from long-term client admission identities, which currently
use platform P-256 hardware keys. It must not be described as ML-DSA device
attestation or ML-DSA TLS certificates.
