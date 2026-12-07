# AuraCore AuraGuard test host

This standalone command isolates the new transport from the regular AuraCore
listener and keeps all test listeners on loopback. It uses its own registry and
certificates. Run `go build .` here to build it.

Create a private test directory containing `server.pem`, `server.key`,
`device-ca.pem` and `device-ca.key`. The server certificate must have a SAN
the test client can validate. Use a dedicated certificate authority for device
certificates. The private key files must have mode 0600. Start with
`auracore-guard -data /path/to/private-test-directory`.

- The pairing listener defaults to `127.0.0.1:19443`. Deliver the private
  `pairing-offer.json` to the test client out of band. The client must trust
  the test server certificate and verify the offer's server pin. Generate the
  proof and submit `POST /pair` with JSON on the same TLS connection. The
  response contains the client certificate in DER.
- The authenticated listener defaults to `127.0.0.1:19444`. It requires a
  registered client certificate and the hybrid TLS key exchange. `GET /ready`
  returns 204. `POST /renew` returns the renewed certificate in DER.
- Use a fresh test directory or remove the expired private offer before
  restarting after a forced stop. Retain the registry to test persistence.
  Never copy production keys or records into this directory.

- The ordered record listener defaults to `127.0.0.1:19445`. The smoke client
  sends 25 alternating `core.hello` and `profile.read` operations, then tries
  to read a different profile. The server gets the device key fingerprint
  from mutual TLS. Local QR enrollment assigns the preview profile and saves
  the test grant. The response contains only the assigned profile ID and
  display name. The server uses an isolated database with synthetic profiles;
  all other record operations are rejected. The test listener triggers early rotation every eight requests.
  The transport also enforces the standard time and packet limits.

This host tests enrollment, authentication, renewal and automatic key
rotation on its own record connection. AuraConnect playback uses a separate
transport until application integration is complete.

## macOS test identity

The smoke client uses a temporary in-memory identity by default. Set
`AURA_GUARD_TEST_KEYCHAIN` to the path of a dedicated macOS test keychain to
retain the device identity between runs. The first run enrolls with the private
offer, and later runs reuse the stored identity and renew its certificate.
Test identities are scoped by the absolute test directory path. This stores
the software Ed25519 key in Keychain, with transient access to the key in the
helper process. It does not provide a hardware-backed Secure Enclave key.

## Optional playback command test

Start the host with `-test-playback` and set `AURA_GUARD_TEST_PLAYBACK=1`
for the smoke client. The client verifies state, sends a pause request on the
request that triggers key rotation, and checks that the pause persists. It also
verifies that the server rejects client-supplied receiver IDs. The synthetic
receiver is scoped to the verified device key. No production player is contacted.

AuraBox Desktop can confirm the same pause using libVLC and a local test video.
Start the host with `-test-playback` and run AuraBox with
`--auraguard-check <guard-smoke> <private-test-directory> <local-test-video>`.
The diagnostic plays the video with a dummy output, handles the pause event
only after the authenticated key change, and checks that progress stops.
