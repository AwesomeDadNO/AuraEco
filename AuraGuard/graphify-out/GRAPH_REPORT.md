# Graph Report - AuraGuard  (2026-12-06)

## Corpus Check
- Corpus is ~13,844 words - fits in a single context window. You may not need a graph.

## Summary
- 287 nodes · 819 edges · 12 communities (10 shown, 2 thin omitted)
- Extraction: 88% EXTRACTED · 12% INFERRED · 0% AMBIGUOUS · INFERRED: 101 edges (avg confidence: 0.85)
- Token cost: 500 input · 400 output

## Community Hubs (Navigation)
- Client Messages and Device CLI
- Code Pairing and SAS Exchange
- Device HTTP and Test Fixtures
- Device Registry and Authorization
- Epoch Session and Key Rotation
- Sentinel C-FFI Bridge
- Client Channels and Pairing Identity
- Swift CryptoKit Test Vectors
- Unix Filesystem Security Helpers
- Windows Security and Cryptography
- Core Architectural Concepts
- AuraGuard Package Root

## God Nodes (most connected - your core abstractions)
1. `DeviceRegistry` - 19 edges
2. `PublicKeyPin()` - 18 edges
3. `epochSession` - 14 edges
4. `testQRPairing()` - 14 edges
5. `ClientTLS()` - 12 edges
6. `ServerTLS()` - 11 edges
7. `PairingOffer` - 11 edges
8. `QRPairing` - 11 edges
9. `EnrollDeviceHTTP()` - 11 edges
10. `testRenewDeviceCertificate()` - 11 edges

## Surprising Connections (you probably didn't know these)
- `command` --references--> `PairingOffer`  [EXTRACTED]
  cmd/auraguard-client/main.go → pairing.go
- `run()` --calls--> `NewDeviceHTTP()`  [EXTRACTED]
  cmd/auraguard-client/main.go → device_http.go
- `run()` --calls--> `PublicKeyPin()`  [EXTRACTED]
  cmd/auraguard-client/main.go → guard.go
- `run()` --calls--> `EnrollDeviceHTTP()`  [EXTRACTED]
  cmd/auraguard-client/main.go → pairing_http.go
- `run()` --calls--> `VerifyPairingCode()`  [EXTRACTED]
  cmd/auraguard-client/main.go → codepairing_http.go

## Import Cycles
- None detected.

## Communities (12 total, 2 thin omitted)

### Community 1 - "Code Pairing and SAS Exchange"
Cohesion: 0.09
Nodes (19): CodeAnswer, CodeChallenge, CodeConfirmation, CodePairingClient, CodePairingSession, keyEpoch, session, AnswerCodePairing() (+11 more)

### Community 2 - "Device HTTP and Test Fixtures"
Cohesion: 0.13
Nodes (29): NewDeviceHTTP(), OpenDeviceRegistry(), TestDeviceRegistryRejectsInvalidState(), TestDeviceRegistryRestarts(), TestStoreWriteFailure(), TestDeviceRevocationClosesLiveTLS(), testDeviceCA(), TestDeviceCertificate() (+21 more)

### Community 3 - "Device Registry and Authorization"
Cohesion: 0.16
Nodes (14): DeviceRegistry, deviceState, P256PairingProof, PairingOffer, PairingProof, QRPairing, issueDeviceCertificate(), BeginQRPairing() (+6 more)

### Community 4 - "Epoch Session and Key Rotation"
Cohesion: 0.14
Nodes (11): epochSession, RecordClient, recordTransport, epochSessionFromTLS(), newEpochSession(), TestEpochHandoff(), TestEpochRejectsUnauthenticatedTransport(), OpenRecordTransport() (+3 more)

### Community 5 - "Sentinel C-FFI Bridge"
Cohesion: 0.12
Nodes (11): sentinel_hybrid_rekey(), sentinel_hybrid_sign(), sentinel_hybrid_sign_v2(), sentinel_hybrid_verify(), sentinel_hybrid_verify_v2(), sentinel_revoke_device(), signPayload(), verifyPayload() (+3 more)

### Community 6 - "Client Channels and Pairing Identity"
Cohesion: 0.10
Nodes (8): command, signingChannel, CodePairedIdentity, DeviceHTTP, main(), readLine(), run(), VerifyPairingCode()

### Community 7 - "Swift CryptoKit Test Vectors"
Cohesion: 0.13
Nodes (10): CryptoKit, Foundation, GuardKeyError, invalidRequest, unavailable, privateKey(), run(), Security (+2 more)

### Community 8 - "Unix Filesystem Security Helpers"
Cohesion: 0.21
Nodes (5): PrivatePath(), ProtectPrivateDirectory(), currentSID(), PrivatePath(), ProtectPrivateDirectory()

### Community 9 - "Windows Security and Cryptography"
Cohesion: 0.27
Nodes (5): loadKey(), main(), publicKey(), run(), wchar()

### Community 10 - "Core Architectural Concepts"
Cohesion: 0.40
Nodes (5): AuraGuard, Device Registry, Key Rotation Epoch, Record Format v1, X25519MLKEM768

## Knowledge Gaps
- **8 isolated node(s):** `auraguard`, `Security`, `invalidRequest`, `unavailable`, `CryptoKit` (+3 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 46 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **2 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `DeviceRegistry` connect `Device Registry and Authorization` to `Client Messages and Device CLI`, `Code Pairing and SAS Exchange`, `Device HTTP and Test Fixtures`, `Epoch Session and Key Rotation`?**
  _High betweenness centrality (0.045) - this node is a cross-community bridge._
- **What connects `auraguard`, `Security`, `invalidRequest` to the rest of the system?**
  _8 weakly-connected nodes found - possible missing edges._
- **Should `Code Pairing and SAS Exchange` be split into smaller, more focused modules?**
  _Cohesion score 0.09390243902439024 - nodes in this community are weakly interconnected._
- **Why does `DeviceHTTP` connect `Client Channels and Pairing Identity` to `Client Messages and Device CLI`, `Device HTTP and Test Fixtures`?**
  _High betweenness centrality (0.037) - this node is a cross-community bridge._
- **Should `Device HTTP and Test Fixtures` be split into smaller, more focused modules?**
  _Cohesion score 0.13076923076923078 - nodes in this community are weakly interconnected._
- **Why does `epochSession` connect `Epoch Session and Key Rotation` to `Code Pairing and SAS Exchange`?**
  _High betweenness centrality (0.030) - this node is a cross-community bridge._
- **Should `Epoch Session and Key Rotation` be split into smaller, more focused modules?**
  _Cohesion score 0.14039408866995073 - nodes in this community are weakly interconnected._