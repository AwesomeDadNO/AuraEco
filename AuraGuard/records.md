# AuraGuard record format v1

Internal test format for ordered, reliable transport. Before use in an app, bind
each session instance to a fresh, authenticated secret. Deriving another session
from the same secret with counters reset would reuse AES-GCM nonces.

Derive two 32-byte keys with HKDF-SHA384 and empty salt. The info strings are
`AuraGuard record v1: client to server` and
`AuraGuard record v1: server to client`. Each direction has its own counter
starting at 1. The header is a format-version byte (1) followed by the 64-bit
big-endian counter. The 12-byte nonce is four zero bytes followed by that same
counter. AAD is the header followed by caller-supplied metadata. The record is
header, ciphertext, then the 16-byte authentication tag.

The receiver requires the next consecutive sequence number and advances only
after successful authentication. Payload is limited to 1 MiB and metadata to
4 KiB per record. Each direction stops at 100,000 records, and the session expires
after 15 minutes. The transport must replace the expired session with fresh
authenticated key material.

`testdata/records-v1.json` contains public test data for both directions, produced
with Apple CryptoKit. Run `swift testdata/vector.swift` on macOS to regenerate it.
