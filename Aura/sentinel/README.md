# Sentinel Jarvis module

AuraCore is a Go application. This standalone Gradle module is supervised by
`internal/jarvis`; it is not a Gradle dependency of a Kotlin Core host.

Build with a Java runtime supporting JVM 22 and FFM, plus Go 1.27:

```
/path/to/AuraBox/gradlew --offline test installDist
```

The installation is `build/install/sentinel`, containing `lib/`, `native/` and
`runtime/`. Copy that whole directory beside Core as `jarvis/`, or to macOS
`AuraCore.app/Contents/Resources/jarvis/`. A runtime/native library must match the
target operating system and architecture. A build on macOS is not a Windows
installation. The source installation can be selected with Core's `-jarvis-home`.

Core owns the worker lifecycle and private stdin/stdout protocol. There is no
worker network listener. Its memory-encryption key is sealed by the Core vault
and supplied over the inherited pipe, never command-line arguments. Default mode
is `DRY_RUN`. An unavailable module is displayed as unavailable. The admin API
provides status and explicit enable/mode controls under `/api/v1/jarvis`; the
rendered module report is admin-only at `/api/v1/jarvis/page`.

Confirmed AuraGuard enrollments enter `onAuraConnectPaired`; security events
enter the local baseline store. Unauthenticated source addresses are observations,
not cryptographically trusted device IDs. Core remains the admission/revocation
authority. A local Jarvis shadow certificate or epoch does not replace a Core
transport certificate or perform a network key exchange.

The corrected native signing ABI uses Ed25519 and real ML-DSA-65. Old 128-byte
hash-tag signatures are rejected. This signer is for local worker payloads,
not a persistent AuraStore signing authority or hardware ML-DSA device identity.

This integration does not enable autonomous source rewriting, model downloads or
code deployment. `SelfPatchingPipeline` remains a separate local component and is
not exposed through Core's admin worker protocol.
